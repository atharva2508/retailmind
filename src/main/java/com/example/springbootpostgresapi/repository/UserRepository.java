package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.User;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    Optional<User> findByEmail(String email);

    List<User> findByActiveTrueAndOrganizationIdOrderByUsername(Long organizationId);

    List<User> findByActiveTrueAndStoreIdOrderByUsername(Long storeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.active = true and u.role = 'ROLE_ADMIN' and u.organizationId = :organizationId order by u.id")
    List<User> lockActiveAdmins(@Param("organizationId") Long organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.active = true and u.username = :username")
    Optional<User> lockActiveByUsername(@Param("username") String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.active = true and u.id = :id")
    Optional<User> lockActiveById(@Param("id") Long id);

    // The version is compared by the database after the lock is granted, so a user read earlier cannot hide a change.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.active = true and u.id = :id and u.tokenVersion = :tokenVersion")
    Optional<User> lockActiveByIdAndTokenVersion(@Param("id") Long id, @Param("tokenVersion") int tokenVersion);
}
