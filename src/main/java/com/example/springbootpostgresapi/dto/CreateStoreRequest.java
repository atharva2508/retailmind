package com.example.springbootpostgresapi.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Same rules as the first store in RegisterRequest. */
public record CreateStoreRequest(
        @NotBlank(message = "Store code is required")
        @Pattern(regexp = "^[A-Za-z0-9-]{2,20}$", message = "Store code must be 2-20 letters, digits or hyphens") String storeCode,
        @NotBlank(message = "Store name is required") @Size(max = 100, message = "Store name must be at most 100 characters") String name
) {
}
