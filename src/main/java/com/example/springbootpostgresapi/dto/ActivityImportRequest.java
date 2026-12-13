package com.example.springbootpostgresapi.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/** One store's order lines or return lines as they stand at the end of one day. Times are text: "2026-12-12 09:10". */
public record ActivityImportRequest<T>(
        @NotNull Long storeId,
        @NotBlank String fileName,
        @NotBlank String asOf,
        @NotEmpty @Size(max = 10000) @Valid List<@NotNull T> rows
) {
    public record OrderRow(
            @NotBlank @Size(max = 255) String orderId,
            @NotNull @Min(1) @Max(1_000_000) Integer lineNo,
            @NotBlank String sku,
            @NotNull @Min(1) @Max(1_000_000) Integer qtyOrdered,
            @NotNull @Min(0) @Max(1_000_000) Integer qtyConfirmed,
            @NotNull @Min(0) @Max(1_000_000) Integer qtyCancelled,
            @NotNull @Min(0) @Max(1_000_000) Integer qtyShipped,
            String cancelReason,
            String createdAt,
            String confirmedAt,
            String cancelledAt,
            String shippedAt
    ) {}

    public record ReturnRow(
            @NotBlank @Size(max = 255) String returnId,
            @NotNull @Min(1) @Max(1_000_000) Integer lineNo,
            @NotBlank String sku,
            @NotNull @Min(1) @Max(1_000_000) Integer qty,
            @NotBlank String returnCode,
            String receivedAt,
            String movedToBalAt,
            String sentToVendorAt,
            @Size(max = 255) String sourceOrderId
    ) {}
}
