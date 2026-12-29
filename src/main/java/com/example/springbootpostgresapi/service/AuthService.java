package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.AuthResponse;
import com.example.springbootpostgresapi.dto.ChangePasswordRequest;
import com.example.springbootpostgresapi.dto.LoginRequest;
import com.example.springbootpostgresapi.dto.RegisterRequest;
import com.example.springbootpostgresapi.dto.TokenRefreshRequest;
import com.example.springbootpostgresapi.entity.Organization;
import com.example.springbootpostgresapi.entity.Store;
import com.example.springbootpostgresapi.entity.User;
import com.example.springbootpostgresapi.repository.OrganizationRepository;
import com.example.springbootpostgresapi.repository.RefreshTokenRepository;
import com.example.springbootpostgresapi.repository.StoreRepository;
import com.example.springbootpostgresapi.repository.UserRepository;
import com.example.springbootpostgresapi.security.AppUserDetails;
import com.example.springbootpostgresapi.security.JwtService;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final int MAX_FAILURES = 5;
    private static final Duration LOCK_TIME = Duration.ofMinutes(15);
    private static final int MAX_TRACKED_USERNAMES = 10_000;

    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;
    private final StoreRepository storeRepository;
    private final RefreshTokenService refreshTokenService;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;
    private final AuditEventService auditEventService;

    // Keyed by username + client address, so a stranger guessing passwords locks only themself out,
    // not the real owner logging in from somewhere else.
    // ponytail: in-memory, per instance. Move to DB or Redis when running more than one instance.
    // Behind a reverse proxy getRemoteAddr() is the proxy: configure server.forward-headers-strategy.
    private final Map<String, Attempts> failedLogins = new ConcurrentHashMap<>();

    // Client address -> {window start, attempts}. Same in-memory caveat as the lockout map.
    private final Map<String, long[]> registrations = new ConcurrentHashMap<>();
    private static final long HOUR_MS = 3_600_000;

    @Value("${app.register.max-per-hour:5}")
    private int maxRegistrationsPerHour;

    /** Usernames and emails are compared case-insensitively by storing and looking them up in lower case. */
    public static String normalize(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }

    /** A new organization with its first store. The person who signs up is its admin, and has no access to any other. */
    @Transactional
    public AuthResponse register(RegisterRequest request, String clientAddress) {
        checkRegistrationLimit(clientAddress);
        String username = normalize(request.username());
        String email = normalize(request.email());
        checkPassword(request.password(), username);
        if (userRepository.findByUsername(username).isPresent() || userRepository.findByEmail(email).isPresent()) {
            // One message for both, so the response does not say which one exists.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Username or email is not available");
        }

        Organization organization = organizationRepository.save(Organization.builder().name(request.organizationName().trim()).build());
        Store store = storeRepository.save(Store.builder()
                .organizationId(organization.getId())
                .storeCode(request.storeCode().toUpperCase(Locale.ROOT))
                .name(request.storeName().trim())
                .build());
        User user = User.builder()
                .username(username)
                .email(email)
                .password(passwordEncoder.encode(request.password()))
                .role("ROLE_ADMIN")
                .organizationId(organization.getId())
                .storeId(store.getId())
                .build();

        userRepository.save(user);
        auditEventService.log(organization.getId(), "ORGANIZATION_CREATED", "ORGANIZATION", organization.getId(), store.getId(), username,
                "Signed up " + organization.getName() + " with store " + store.getStoreCode());
        return issueTokens(user, refreshTokenService.create(user, refreshExpiry()));
    }

    public AuthResponse login(LoginRequest request, String clientAddress) {
        String username = normalize(request.username());
        String key = username + "|" + clientAddress;
        // Counted for every username, existing or not, so lockout does not reveal which accounts exist.
        int attempt = countAttempt(key, "Too many failed logins, try again later");

        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(username, request.password()));
        } catch (InternalAuthenticationServiceException e) {
            // The user lookup itself failed (database down). Not a wrong password: do not count or audit it.
            failedLogins.computeIfPresent(key, (k, old) -> new Attempts(old.count() - 1, old.last()));
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable");
        } catch (AuthenticationException e) {
            // Only real accounts are audited, and the lock is logged once, so guessing cannot flood the audit trail.
            userRepository.findByUsername(username).ifPresent(known -> {
                auditLogin("LOGIN_FAILED", username, known);
                if (attempt == MAX_FAILURES) {
                    auditLogin("LOGIN_LOCKED", username, known);
                }
            });
            throw e;
        }
        failedLogins.remove(key);

        AppUserDetails userDetails = (AppUserDetails) authentication.getPrincipal();
        User user = userRepository.findByUsername(userDetails.getUsername())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized"));
        // Refused when the password was changed or reset since the check above.
        RefreshTokenService.RotatedToken session = refreshTokenService.createIfUnchanged(user.getId(), userDetails.getTokenVersion(), refreshExpiry());
        auditLogin("LOGIN_SUCCESS", user.getUsername(), user);
        return issueTokens(session.user(), session.rawToken());
    }

    // The typed username is attacker-controlled, so cap it before it goes into the audit table.
    private void auditLogin(String action, String username, User user) {
        String actor = username == null ? "" : username.substring(0, Math.min(username.length(), 100));
        auditEventService.log(user.getOrganizationId(), action, "USER", user.getId(), null, actor, action);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthResponse refreshToken(TokenRefreshRequest request) {
        RefreshTokenService.RotatedToken rotated = refreshTokenService.rotate(request.refreshToken());
        return issueTokens(rotated.user(), rotated.rawToken());
    }

    /** Needs the current password, so an unattended or stolen session cannot take the account over. Returns a new session. */
    @Transactional(noRollbackFor = ResponseStatusException.class) // keeps the audit rows of a wrong guess
    public AuthResponse changePassword(ChangePasswordRequest request, String username, String clientAddress) {
        String key = username + "|" + clientAddress;
        int attempt = countAttempt(key, "Too many wrong passwords, try again later");
        User user = userRepository.lockActiveByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthorized"));
        if (!passwordEncoder.matches(request.currentPassword(), user.getPassword())) {
            auditLogin("PASSWORD_CHANGE_FAILED", username, user);
            if (attempt == MAX_FAILURES) {
                auditLogin("LOGIN_LOCKED", username, user);
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The current password is wrong");
        }
        failedLogins.remove(key);
        if (request.newPassword().equals(request.currentPassword())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The new password must be different");
        }
        setPassword(user, request.newPassword(), false);
        auditEventService.log(user.getOrganizationId(), "PASSWORD_CHANGED", "USER", user.getId(), null, username, username + " changed their password");
        return issueTokens(user, refreshTokenService.create(user, refreshExpiry()));
    }

    /** Stores a new password and ends every session of the user. The caller holds a lock on the row and runs in a transaction. */
    void setPassword(User user, String password, boolean temporary) {
        checkPassword(password, user.getUsername());
        user.setPassword(passwordEncoder.encode(password));
        user.setMustChangePassword(temporary);
        user.setTokenVersion(user.getTokenVersion() + 1);
        userRepository.flush();
        refreshTokenRepository.revokeAllForUser(user);
        // Someone who forgot their password has probably locked themselves out as well.
        failedLogins.keySet().removeIf(key -> key.startsWith(user.getUsername() + "|"));
    }

    /** What every way of setting a password has in common. The minimum length is on the request classes. */
    static void checkPassword(String password, String username) {
        if (password.equalsIgnoreCase(username)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The password must not be the username");
        }
        // bcrypt only reads the first 72 bytes; anything longer would be silently cut.
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password is too long");
        }
    }

    public void logout(TokenRefreshRequest request) {
        refreshTokenService.revoke(request.refreshToken());
    }

    // Counts attempts, successful or not, per client address and hour.
    private void checkRegistrationLimit(String clientAddress) {
        long now = System.currentTimeMillis();
        if (registrations.size() >= MAX_TRACKED_USERNAMES) {
            registrations.values().removeIf(window -> now - window[0] > HOUR_MS);
        }
        long[] window = registrations.compute(clientAddress, (k, old) ->
                old == null || now - old[0] > HOUR_MS ? new long[] {now, 1} : new long[] {old[0], old[1] + 1});
        if (window[1] > maxRegistrationsPerHour) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many registrations from this address, try again later");
        }
    }

    /**
     * Counts a password check before it runs and returns its number, or answers 429 after MAX_FAILURES. Counting only
     * once a check has failed would let any number of guesses through together. A right password clears the count.
     */
    private int countAttempt(String key, String refusal) {
        Instant now = Instant.now();
        Instant expired = now.minus(LOCK_TIME);
        if (failedLogins.size() >= MAX_TRACKED_USERNAMES) {
            failedLogins.values().removeIf(a -> a.last().isBefore(expired));
        }
        // A refused attempt keeps the old time, so trying again does not make the lock longer.
        Attempts updated = failedLogins.compute(key, (k, old) -> old == null || old.last().isBefore(expired) ? new Attempts(1, now)
                : new Attempts(old.count() + 1, old.count() >= MAX_FAILURES ? old.last() : now));
        if (updated.count() > MAX_FAILURES) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, refusal);
        }
        return updated.count();
    }

    private Instant refreshExpiry() {
        return Instant.now().plusMillis(jwtService.getRefreshExpirationMs());
    }

    private AuthResponse issueTokens(User user, String rawRefreshToken) {
        return new AuthResponse(jwtService.generateAccessToken(new AppUserDetails(user)), rawRefreshToken, user.getUsername(), user.getRole(),
                user.getStoreId(), user.isMustChangePassword());
    }

    private record Attempts(int count, Instant last) {}
}
