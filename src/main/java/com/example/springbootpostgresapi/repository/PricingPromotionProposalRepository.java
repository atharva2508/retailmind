package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.PricingPromotionProposal;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PricingPromotionProposalRepository extends JpaRepository<PricingPromotionProposal, Long> {
    List<PricingPromotionProposal> findByStatusAndStoreIdInOrderByCreatedAtDesc(String status, java.util.Collection<Long> storeIds);

    List<PricingPromotionProposal> findByStoreIdInOrderByCreatedAtDesc(java.util.Collection<Long> storeIds);

    List<PricingPromotionProposal> findByStatusAndStoreIdOrderByCreatedAtDesc(String status, Long storeId);
}
