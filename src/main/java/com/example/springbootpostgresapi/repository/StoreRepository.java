package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.Store;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface StoreRepository extends JpaRepository<Store, Long> {

    Optional<Store> findByOrganizationIdAndStoreCode(Long organizationId, String storeCode);

    Optional<Store> findByIdAndOrganizationId(Long id, Long organizationId);

    List<Store> findByOrganizationId(Long organizationId);

    List<Store> findByIdInOrderById(Collection<Long> ids);
}
