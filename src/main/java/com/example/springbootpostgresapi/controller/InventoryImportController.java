package com.example.springbootpostgresapi.controller;

import com.example.springbootpostgresapi.dto.ActivityImportRequest;
import com.example.springbootpostgresapi.dto.InventoryImportRequest;
import com.example.springbootpostgresapi.service.ActivityImportService;
import com.example.springbootpostgresapi.service.InventoryImportService;
import com.example.springbootpostgresapi.service.StoreAccessService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class InventoryImportController {

    private final InventoryImportService inventoryImportService;
    private final ActivityImportService activityImportService;
    private final StoreAccessService storeAccessService;

    @PostMapping("/api/admin/inventory-imports/synthetic")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Map<String, Object>> applySyntheticImport(@Valid @RequestBody InventoryImportRequest request, Authentication authentication) {
        return ResponseEntity.ok(inventoryImportService.applySyntheticImport(request, storeAccessService.scope(authentication).organizationId(), authentication.getName()));
    }

    @PostMapping("/api/admin/order-imports")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> importOrders(@Valid @RequestBody ActivityImportRequest<ActivityImportRequest.OrderRow> request, Authentication authentication) {
        return activityImportService.importOrders(request, storeAccessService.scope(authentication).organizationId(), authentication.getName());
    }

    @PostMapping("/api/admin/return-imports")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> importReturns(@Valid @RequestBody ActivityImportRequest<ActivityImportRequest.ReturnRow> request, Authentication authentication) {
        return activityImportService.importReturns(request, storeAccessService.scope(authentication).organizationId(), authentication.getName());
    }

    @GetMapping("/api/admin/inventory-imports")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> getRecentImports(Authentication authentication) {
        return ResponseEntity.ok(inventoryImportService.getRecentImports(storeAccessService.scope(authentication)));
    }
}
