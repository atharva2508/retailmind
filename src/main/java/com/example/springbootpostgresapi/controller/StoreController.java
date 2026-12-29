package com.example.springbootpostgresapi.controller;

import com.example.springbootpostgresapi.entity.Organization;
import com.example.springbootpostgresapi.repository.OrganizationRepository;
import com.example.springbootpostgresapi.repository.StoreRepository;
import com.example.springbootpostgresapi.service.StoreAccessService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class StoreController {

    private final StoreAccessService storeAccessService;
    private final StoreRepository storeRepository;
    private final OrganizationRepository organizationRepository;

    public record StoreView(Long id, String storeCode, String name, String organizationName) {}

    /** The stores the caller may work in: all of their organization for an admin, otherwise their own. */
    @GetMapping("/api/stores")
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER','REVIEWER','USER')")
    public List<StoreView> listStores(Authentication authentication) {
        StoreAccessService.Scope scope = storeAccessService.scope(authentication);
        String organization = organizationRepository.findById(scope.organizationId()).map(Organization::getName).orElse(null);
        return storeRepository.findByIdInOrderById(scope.storeIds()).stream()
                .map(store -> new StoreView(store.getId(), store.getStoreCode(), store.getName(), organization))
                .toList();
    }
}
