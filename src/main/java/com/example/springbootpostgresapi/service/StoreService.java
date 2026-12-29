package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.CreateStoreRequest;
import com.example.springbootpostgresapi.entity.Organization;
import com.example.springbootpostgresapi.entity.Store;
import com.example.springbootpostgresapi.repository.OrganizationRepository;
import com.example.springbootpostgresapi.repository.StoreRepository;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreRepository storeRepository;
    private final OrganizationRepository organizationRepository;
    private final StoreAccessService storeAccessService;
    private final AuditEventService auditEventService;

    public record StoreView(Long id, String storeCode, String name, String organizationName) {}

    /** The stores the caller may work in: all of their organization for an admin, otherwise their own. */
    @Transactional(readOnly = true)
    public List<StoreView> list(Authentication authentication) {
        StoreAccessService.Scope scope = storeAccessService.scope(authentication);
        String organization = organizationName(scope);
        return storeRepository.findByIdInOrderById(scope.storeIds()).stream().map(store -> view(store, organization)).toList();
    }

    /** Always in the caller's own organization. The code cannot change later: upload files are named after it. */
    @Transactional
    public StoreView create(CreateStoreRequest request, Authentication authentication) {
        StoreAccessService.Scope scope = storeAccessService.scope(authentication);
        String code = request.storeCode().toUpperCase(Locale.ROOT);
        if (storeRepository.findByOrganizationIdAndStoreCode(scope.organizationId(), code).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have a store with code " + code);
        }
        Store store = storeRepository.saveAndFlush(Store.builder().organizationId(scope.organizationId()).storeCode(code).name(request.name().trim()).build());
        auditEventService.log(scope.organizationId(), "STORE_CREATED", "STORE", store.getId(), store.getId(), authentication.getName(),
                "Added store " + code + ", " + store.getName());
        return view(store, organizationName(scope));
    }

    private String organizationName(StoreAccessService.Scope scope) {
        return organizationRepository.findById(scope.organizationId()).map(Organization::getName).orElse(null);
    }

    private static StoreView view(Store store, String organization) {
        return new StoreView(store.getId(), store.getStoreCode(), store.getName(), organization);
    }
}
