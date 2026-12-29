package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.CreateUserRequest;
import com.example.springbootpostgresapi.dto.ResetPasswordRequest;
import com.example.springbootpostgresapi.dto.UpdateUserRequest;
import com.example.springbootpostgresapi.entity.Store;
import com.example.springbootpostgresapi.entity.User;
import com.example.springbootpostgresapi.repository.RefreshTokenRepository;
import com.example.springbootpostgresapi.repository.StoreRepository;
import com.example.springbootpostgresapi.repository.UserRepository;
import com.example.springbootpostgresapi.service.StoreAccessService.Scope;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Accounts, as managed by other people. An admin manages everyone in their organization. A store manager adds and removes plain staff
 * (ROLE_USER) in their own store only: a manager who could create a reviewer could approve their own proposals.
 * Nobody changes or deletes their own account here, so nobody can lock themselves out.
 */
@Service
@RequiredArgsConstructor
public class UserAdminService {

    private static final String ADMIN = "ROLE_ADMIN";
    private static final String STAFF = "ROLE_USER";
    private static final Set<String> ROLES = Set.of(ADMIN, "ROLE_STORE_MANAGER", "ROLE_REVIEWER", STAFF);

    private final UserRepository userRepository;
    private final StoreRepository storeRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final StoreAccessService storeAccessService;
    private final PasswordEncoder passwordEncoder;
    private final AuthService authService;
    private final AuditEventService auditEventService;

    /** canManage tells the client which buttons to show; every rule is checked again on the request itself. */
    public record UserView(Long id, String username, String email, String role, Long storeId, LocalDateTime createdAt, boolean canManage) {}

    @Transactional(readOnly = true)
    public List<UserView> list(Authentication authentication) {
        Scope scope = storeAccessService.scope(authentication);
        List<User> users = scope.storeId() == null ? userRepository.findByActiveTrueAndOrganizationIdOrderByUsername(scope.organizationId())
                : userRepository.findByActiveTrueAndStoreIdOrderByUsername(scope.storeId());
        return users.stream().map(user -> view(user, scope, authentication.getName())).toList();
    }

    @Transactional
    public UserView create(CreateUserRequest request, Authentication authentication) {
        Scope scope = storeAccessService.scope(authentication);
        Long storeId = request.storeId();
        if (scope.storeId() != null) {
            if (!STAFF.equals(request.role())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A store manager can only create staff accounts");
            }
            if (storeId != null && !storeId.equals(scope.storeId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A store manager can only create accounts in their own store");
            }
            storeId = scope.storeId();
        }
        checkRoleAndStore(request.role(), storeId, scope);
        String username = AuthService.normalize(request.username());
        AuthService.checkPassword(request.password(), username);
        String email = AuthService.normalize(request.email());
        // Deleted users still count: their username stays reserved.
        if (userRepository.findByUsername(username).isPresent() || userRepository.findByEmail(email).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username or email is not available");
        }
        User user = userRepository.saveAndFlush(User.builder().username(username).email(email)
                .password(passwordEncoder.encode(request.password())).role(request.role()).organizationId(scope.organizationId()).storeId(storeId)
                .mustChangePassword(true).build()); // whoever made the account knows this password
        audit("USER_CREATED", user, authentication, "Created " + username + " as " + describe(user));
        return view(user, scope, authentication.getName());
    }

    /** Takes effect on the user's next request: role and store are read from the database every time. */
    @Transactional
    public UserView update(Long id, UpdateUserRequest request, Authentication authentication) {
        Scope scope = storeAccessService.scope(authentication);
        checkRoleAndStore(request.role(), request.storeId(), scope);
        User user = lockForChange(id, scope, authentication);
        // The store's manager can create and reset staff accounts, so they may know this password. With it they could
        // approve their own proposals.
        if (STAFF.equals(user.getRole()) && user.getStoreId() != null && !STAFF.equals(request.role()) && request.password() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Set a temporary password too: a store manager may know the current one");
        }
        String before = describe(user);
        user.setRole(request.role());
        user.setStoreId(request.storeId());
        audit("USER_UPDATED", user, authentication, "Changed " + user.getUsername() + " from " + before + " to " + describe(user));
        if (request.password() != null) {
            authService.setPassword(user, request.password(), true);
            audit("PASSWORD_RESET", user, authentication, "Reset the password of " + user.getUsername());
        }
        return view(user, scope, authentication.getName());
    }

    /** Ends access at once and erases email and password. The row stays, so nobody else can take over the name in the history. */
    @Transactional
    public void delete(Long id, Authentication authentication) {
        User user = lockForChange(id, storeAccessService.scope(authentication), authentication);
        user.setActive(false);
        user.setEmail("deleted-" + UUID.randomUUID() + "@deleted.invalid");
        user.setPassword("deleted");
        userRepository.flush();
        refreshTokenRepository.revokeAllForUser(user);
        audit("USER_DELETED", user, authentication, "Deleted " + user.getUsername() + ", was " + describe(user));
    }

    /** Sets a temporary password: it ends the user's sessions and only lets them choose their own. */
    @Transactional
    public void resetPassword(Long id, ResetPasswordRequest request, Authentication authentication) {
        User user = lockForChange(id, storeAccessService.scope(authentication), authentication);
        authService.setPassword(user, request.password(), true);
        audit("PASSWORD_RESET", user, authentication, "Reset the password of " + user.getUsername());
    }

    /** A user this caller may change: anyone else in the organization for an admin, staff of their own store for a manager. */
    private User lockForChange(Long id, Scope scope, Authentication authentication) {
        // Admin rows first, always in the same order: two admins removing each other at the same moment must not both succeed.
        List<User> admins = userRepository.lockActiveAdmins(scope.organizationId());
        User user = userRepository.lockActiveById(id)
                .filter(found -> scope.organizationId().equals(found.getOrganizationId()))
                .filter(found -> scope.storeId() == null || scope.storeId().equals(found.getStoreId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + id));
        if (user.getUsername().equals(authentication.getName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot change or delete your own account");
        }
        if (scope.storeId() != null && !STAFF.equals(user.getRole())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A store manager can only manage staff accounts");
        }
        if (ADMIN.equals(user.getRole()) && admins.size() < 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This is the last admin");
        }
        return user;
    }

    private void checkRoleAndStore(String role, Long storeId, Scope scope) {
        if (!ROLES.contains(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Role must be ROLE_ADMIN, ROLE_STORE_MANAGER, ROLE_REVIEWER or ROLE_USER");
        }
        if (storeId == null && !ADMIN.equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a store. Only an admin works without one");
        }
        if (storeId != null && storeRepository.findByIdAndOrganizationId(storeId, scope.organizationId()).filter(Store::isActive).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Store not found or inactive: " + storeId);
        }
    }

    private static UserView view(User user, Scope scope, String caller) {
        boolean canManage = !user.getUsername().equals(caller) && (scope.storeId() == null || STAFF.equals(user.getRole()));
        return new UserView(user.getId(), user.getUsername(), user.getEmail(), user.getRole(), user.getStoreId(), user.getCreatedAt(), canManage);
    }

    private static String describe(User user) {
        return user.getRole() + (user.getStoreId() == null ? " with no store" : " in store " + user.getStoreId());
    }

    private void audit(String action, User user, Authentication authentication, String details) {
        auditEventService.log(user.getOrganizationId(), action, "USER", user.getId(), user.getStoreId(), authentication.getName(), details);
    }
}
