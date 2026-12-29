package com.example.springbootpostgresapi.controller;

import com.example.springbootpostgresapi.dto.CreateUserRequest;
import com.example.springbootpostgresapi.dto.ResetPasswordRequest;
import com.example.springbootpostgresapi.dto.UpdateUserRequest;
import com.example.springbootpostgresapi.service.UserAdminService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserAdminService userAdminService;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER')")
    public List<UserAdminService.UserView> list(Authentication authentication) {
        return userAdminService.list(authentication);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER')")
    public UserAdminService.UserView create(@Valid @RequestBody CreateUserRequest request, Authentication authentication) {
        return userAdminService.create(request, authentication);
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public UserAdminService.UserView update(@PathVariable Long id, @Valid @RequestBody UpdateUserRequest request, Authentication authentication) {
        return userAdminService.update(id, request, authentication);
    }

    @PutMapping("/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER')")
    public void resetPassword(@PathVariable Long id, @Valid @RequestBody ResetPasswordRequest request, Authentication authentication) {
        userAdminService.resetPassword(id, request, authentication);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER')")
    public void delete(@PathVariable Long id, Authentication authentication) {
        userAdminService.delete(id, authentication);
    }
}
