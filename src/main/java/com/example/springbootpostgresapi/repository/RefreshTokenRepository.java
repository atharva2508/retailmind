package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.RefreshToken;
import com.example.springbootpostgresapi.entity.User;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    // Only the id: loading the user before locking it would keep the old values.
    @Query("select t.user.id from RefreshToken t where t.tokenHash = :tokenHash")
    Optional<Long> findUserIdByTokenHash(@Param("tokenHash") String tokenHash);

    @Query("select t.id from RefreshToken t where t.user = :user and t.sessionId = :sessionId and t.revoked = true order by t.id desc")
    List<Long> findUsedIdsNewestFirst(@Param("user") User user, @Param("sessionId") String sessionId);

    // Sessions that still work come before ended ones.
    @Query("select t.sessionId from RefreshToken t where t.user = :user group by t.sessionId "
            + "order by min(case when t.revoked = true then 1 else 0 end), max(t.id) desc")
    List<String> findSessionIdsBestFirst(@Param("user") User user);

    @Modifying
    @Query("delete from RefreshToken t where t.user = :user and t.sessionId in :sessionIds")
    int deleteSessions(@Param("user") User user, @Param("sessionIds") List<String> sessionIds);

    // Atomic: only one caller can revoke an active token, so concurrent rotation of the same token cannot both win.
    @Modifying
    @Query("update RefreshToken t set t.revoked = true where t.id = :id and t.revoked = false")
    int revokeIfActive(@Param("id") Long id);

    @Modifying
    @Query("update RefreshToken t set t.revoked = true where t.sessionId = :sessionId and t.user = :user")
    int revokeSession(@Param("user") User user, @Param("sessionId") String sessionId);

    @Modifying
    @Query("update RefreshToken t set t.revoked = true where t.user = :user")
    int revokeAllForUser(@Param("user") User user);

    @Modifying
    @Query("delete from RefreshToken t where t.expiryDate < :now")
    int deleteExpired(@Param("now") Instant now);
}
