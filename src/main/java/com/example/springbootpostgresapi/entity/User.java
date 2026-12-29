package com.example.springbootpostgresapi.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

@Entity
@Table(name = "app_users")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String password;

    @Column(nullable = false)
    @Builder.Default
    private String role = "ROLE_USER";

    @Column(nullable = false)
    private Long organizationId;

    // Null means no store assigned yet: StoreAccessService denies every store-scoped request.
    @Column
    private Long storeId;

    // False means deleted. The row stays so the username cannot be taken by someone else.
    @Column(nullable = false)
    @Builder.Default
    private boolean active = true;

    // Set when someone else chose the password. Until it is replaced, the JWT filter allows nothing but that.
    @Column(nullable = false)
    private boolean mustChangePassword;

    // Goes up when the password changes. A token carrying an older number is refused.
    @Column(nullable = false)
    private int tokenVersion;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
