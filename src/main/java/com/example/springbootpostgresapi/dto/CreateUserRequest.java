package com.example.springbootpostgresapi.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** An account made by an admin or a store manager. storeId may be left out by a store manager (their own) or for an admin account. */
public record CreateUserRequest(
        @NotBlank(message = "Username is required")
        @Pattern(regexp = "^[A-Za-z0-9._-]{3,50}$", message = "Username must be 3-50 letters, digits, dot, underscore or hyphen") String username,
        @NotBlank(message = "Email is required") @Email(message = "Email should be valid") @Size(max = 255) String email,
        @NotBlank(message = "Password is required") @Size(min = 8, max = 72, message = "Password must be 8 to 72 characters") String password,
        @NotBlank(message = "Role is required") String role,
        Long storeId
) {
}
