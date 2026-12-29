package com.example.springbootpostgresapi.dto;

import jakarta.validation.constraints.NotBlank;

public record UpdateUserRequest(@NotBlank(message = "Role is required") String role, Long storeId) {
}
