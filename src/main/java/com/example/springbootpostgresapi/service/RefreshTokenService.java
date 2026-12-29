package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.entity.RefreshToken;
import com.example.springbootpostgresapi.entity.User;
import com.example.springbootpostgresapi.repository.RefreshTokenRepository;
import com.example.springbootpostgresapi.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_SESSIONS_PER_USER = 10;
    private static final int MAX_USED_TOKENS_PER_SESSION = 10;

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;

    /** Starts a session: a first token for a user this transaction created or holds locked. */
    @Transactional
    public String create(User user, Instant expiry) {
        return issue(user, UUID.randomUUID().toString(), expiry);
    }

    /** Starts a session for someone who just proved their password, unless it was changed or the user deleted since then. */
    @Transactional
    public RotatedToken createIfUnchanged(Long userId, int tokenVersion, Instant expiry) {
        User user = userRepository.lockActiveByIdAndTokenVersion(userId, tokenVersion)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized"));
        return new RotatedToken(user, create(user, expiry));
    }

    /**
     * Revokes the presented token and issues a new one with the SAME expiry, so a session never outlives
     * its first login. A token that is already revoked means it was stolen or replayed: end the session it
     * belongs to, and only that one, or any old token could sign the user out everywhere.
     * Must not roll back on the 401, or that would be undone.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public RotatedToken rotate(String raw) {
        User user = lockOwner(raw)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        RefreshToken current = refreshTokenRepository.findByTokenHash(hash(raw))
                .filter(token -> token.getExpiryDate().isAfter(Instant.now()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token"));
        if (refreshTokenRepository.revokeIfActive(current.getId()) == 0) {
            refreshTokenRepository.revokeSession(user, current.getSessionId());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid refresh token");
        }
        return new RotatedToken(user, issue(user, current.getSessionId(), current.getExpiryDate()));
    }

    @Transactional
    public void revoke(String raw) {
        lockOwner(raw).ifPresent(user -> refreshTokenRepository.findByTokenHash(hash(raw))
                .ifPresent(token -> refreshTokenRepository.revokeSession(user, token.getSessionId())));
    }

    /**
     * Every change to a user's tokens first locks the user, as a password change, reset or delete does. Otherwise a
     * token issued while those run is missed by them and lives on, or the two wait for each other and one fails.
     */
    private Optional<User> lockOwner(String raw) {
        return refreshTokenRepository.findUserIdByTokenHash(hash(raw)).flatMap(userRepository::lockActiveById);
    }

    private String issue(User user, String sessionId, Instant expiry) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // Only the hash is stored.
        refreshTokenRepository.save(RefreshToken.builder()
                .tokenHash(hash(raw))
                .user(user)
                .sessionId(sessionId)
                .expiryDate(expiry)
                .revoked(false)
                .build());
        // Two limits, so the table cannot grow without bound and a busy session never pushes out an idle one.
        // A used token older than that is simply unknown: it gets 401 but no longer ends its session.
        List<Long> used = refreshTokenRepository.findUsedIdsNewestFirst(user, sessionId);
        if (used.size() > MAX_USED_TOKENS_PER_SESSION) {
            refreshTokenRepository.deleteAllByIdInBatch(used.subList(MAX_USED_TOKENS_PER_SESSION, used.size()));
        }
        List<String> sessions = refreshTokenRepository.findSessionIdsBestFirst(user);
        if (sessions.size() > MAX_SESSIONS_PER_USER) {
            refreshTokenRepository.deleteSessions(user, sessions.subList(MAX_SESSIONS_PER_USER, sessions.size()));
        }
        return raw;
    }

    // Revoked tokens are kept until expiry so reuse can still be detected.
    @Scheduled(fixedRate = 3_600_000)
    @Transactional
    public void deleteExpired() {
        refreshTokenRepository.deleteExpired(Instant.now());
    }

    private static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record RotatedToken(User user, String rawToken) {}
}
