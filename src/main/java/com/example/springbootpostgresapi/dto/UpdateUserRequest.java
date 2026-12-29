package com.example.springbootpostgresapi.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** password is a new temporary one, needed when store staff get a higher role. */
public record UpdateUserRequest(
        @NotBlank(message = "Role is required") String role,
        Long storeId,
        @Size(min = 8, max = 72, message = "Password must be 8 to 72 characters") String password
) {
}
