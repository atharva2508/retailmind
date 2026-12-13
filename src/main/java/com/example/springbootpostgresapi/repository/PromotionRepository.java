package com.example.springbootpostgresapi.repository;

import com.example.springbootpostgresapi.entity.Promotion;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface PromotionRepository extends JpaRepository<Promotion, Long> {

    /** Promotions of a store that end on or after the given day, soonest start first. */
    List<Promotion> findByStoreIdAndEndDateGreaterThanEqualOrderByStartDateAsc(Long storeId, LocalDate endOnOrAfter);

    /** True when the product already has a promotion in this store that overlaps [start, end]. */
    boolean existsByStoreIdAndProductIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(Long storeId, Long productId, LocalDate end, LocalDate start);

    Optional<Promotion> findFirstByStoreIdAndProductIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(Long storeId, Long productId, LocalDate day, LocalDate sameDay);
}
