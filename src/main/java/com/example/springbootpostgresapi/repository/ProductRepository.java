package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.Product;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {

    // No lookup by SKU or id alone: a SKU exists once per organization, and an id may belong to another one.
    Optional<Product> findByOrganizationIdAndSku(Long organizationId, String sku);

    Optional<Product> findByIdAndOrganizationId(Long id, Long organizationId);

    List<Product> findByOrganizationIdOrderById(Long organizationId);

    boolean existsByOrganizationIdAndSkuIgnoreCase(Long organizationId, String sku);
}
