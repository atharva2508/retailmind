package com.example.springbootpostgresapi.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/** A deal running in one store for a date range, created by applying an approved PROMOTION proposal. */
@Entity
@Table(name = "promotions")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Promotion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long productId;

    @Column(nullable = false, unique = true)
    private Long proposalId;

    /** BUY_X_GET_Y_FREE, MULTIBUY_PRICE, BUY_X_GET_Y_PERCENT_OFF or AMOUNT_OFF. */
    @Column(nullable = false, length = 40)
    private String mechanic;

    /** What shoppers read, e.g. "Buy 1 get 1 free" or "2 for 15". */
    @Column(nullable = false)
    private String label;

    /** The proposal's terms as JSON, kept so the deal can be priced again later. */
    @Column(nullable = false, length = 1000)
    private String terms;

    @Column(nullable = false)
    private LocalDate startDate;

    @Column(nullable = false)
    private LocalDate endDate;

    @Column(nullable = false)
    private String createdBy;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;
}
