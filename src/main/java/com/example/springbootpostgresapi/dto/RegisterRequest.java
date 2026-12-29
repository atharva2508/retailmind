package com.example.springbootpostgresapi.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Signing up creates an organization, its first store and its admin. */
public record RegisterRequest(
        @NotBlank(message = "Username is required")
        @Pattern(regexp = "^[A-Za-z0-9._-]{3,50}$", message = "Username must be 3-50 letters, digits, dot, underscore or hyphen") String username,
        @NotBlank(message = "Email is required") @Email(message = "Email should be valid") @Size(max = 255) String email,
        @NotBlank(message = "Password is required") @Size(min = 8, max = 72, message = "Password must be 8 to 72 characters") String password,
        @NotBlank(message = "Organization name is required") @Size(max = 100, message = "Organization name must be at most 100 characters") String organizationName,
        // Part of every upload file name, so no spaces and no underscore.
        @NotBlank(message = "Store code is required")
        @Pattern(regexp = "^[A-Za-z0-9-]{2,20}$", message = "Store code must be 2-20 letters, digits or hyphens") String storeCode,
        @NotBlank(message = "Store name is required") @Size(max = 100, message = "Store name must be at most 100 characters") String storeName
) {
}
