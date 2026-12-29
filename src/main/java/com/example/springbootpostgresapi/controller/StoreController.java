package com.example.springbootpostgresapi.controller;

import com.example.springbootpostgresapi.dto.CreateStoreRequest;
import com.example.springbootpostgresapi.service.StoreService;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class StoreController {

    private final StoreService storeService;

    @GetMapping("/api/stores")
    @PreAuthorize("hasAnyRole('ADMIN','STORE_MANAGER','REVIEWER','USER')")
    public List<StoreService.StoreView> listStores(Authentication authentication) {
        return storeService.list(authentication);
    }

    @PostMapping("/api/stores")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public StoreService.StoreView createStore(@Valid @RequestBody CreateStoreRequest request, Authentication authentication) {
        return storeService.create(request, authentication);
    }
}
