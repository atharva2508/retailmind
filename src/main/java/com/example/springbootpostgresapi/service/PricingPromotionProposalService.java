package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.CreateProposalRequest;
import com.example.springbootpostgresapi.dto.ReviewProposalRequest;
import com.example.springbootpostgresapi.entity.PricingPromotionProposal;
import com.example.springbootpostgresapi.entity.Product;
import com.example.springbootpostgresapi.entity.Promotion;
import com.example.springbootpostgresapi.repository.PricingPromotionProposalRepository;
import com.example.springbootpostgresapi.repository.ProductRepository;
import com.example.springbootpostgresapi.repository.PromotionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class PricingPromotionProposalService {

    private final PricingPromotionProposalRepository proposalRepository;
    private final ProductRepository productRepository;
    private final InventoryService inventoryService;
    private final AuditEventService auditEventService;
    private final ObjectMapper objectMapper;
    private final PromotionRepository promotionRepository;

    private static final Duration PROPOSAL_TTL = Duration.ofDays(7);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal MAX_PRICE = new BigDecimal("99999999.99");

    public List<PricingPromotionProposal> listAll(StoreAccessService.Scope scope) {
        return proposalRepository.findByStoreIdInOrderByCreatedAtDesc(scope.storeIds());
    }

    public List<PricingPromotionProposal> listPendingReviews(StoreAccessService.Scope scope) {
        return proposalRepository.findByStatusAndStoreIdInOrderByCreatedAtDesc("PENDING_REVIEW", scope.storeIds());
    }

    public List<PricingPromotionProposal> suggestDiscounts(Long storeId) {
        return inventoryService.getLowStock(storeId).stream()
                .limit(5)
                .map(item -> {
                    String sku = String.valueOf(item.get("sku"));
                    return PricingPromotionProposal.builder()
                            .proposalType("DISCOUNT")
                            .targetSku(sku)
                            .status("SUGGESTED")
                            .version(1)
                            .creatorType("SYSTEM")
                            .rationale("Low stock risk in store " + storeId + ": available units " + item.get("available"))
                            .proposedValues("{\"discountPercent\": 10, \"durationDays\": 7}")
                            .sourceRefs("inventory.low-stock.store." + storeId)
                            .createdAt(LocalDateTime.now())
                            .build();
                })
                .toList();
    }

    @Transactional
    public PricingPromotionProposal createProposal(CreateProposalRequest request, Long organizationId, Long storeId, String actor, String creatorType) {
        String sku = request.targetSku().trim().toUpperCase(); // SKUs are stored upper case
        Product product = productRepository.findByOrganizationIdAndSku(organizationId, sku)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown product SKU: " + sku));
        String values = request.proposedValues() == null || request.proposedValues().isBlank() ? "{}" : request.proposedValues();
        String type = normalizeProposalType(request.proposalType());
        requireTypeMatchesChange(type, values);
        if ("PROMOTION".equals(type)) {
            PromotionDeal deal = PromotionDeal.parse(json(values));
            if (deal.startDate().isBefore(LocalDate.now())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startDate must be today or later");
            }
            deal.requireRealSaving(product.getPrice(), HttpStatus.BAD_REQUEST);
        } else {
            newPrice(product, values);
        }

        PricingPromotionProposal proposal = PricingPromotionProposal.builder()
                .proposalType(type)
                .storeId(storeId)
                .targetSku(sku)
                .targetProductId(product.getId())
                .basePrice(product.getPrice())
                .status("PENDING_REVIEW")
                .createdBy(actor)
                .expiresAt(LocalDateTime.now().plus(PROPOSAL_TTL))
                .creatorType(creatorType)
                .rationale(request.rationale() == null || request.rationale().isBlank() ? "Vendor pricing review requested." : request.rationale())
                .proposedValues(values)
                .sourceRefs(request.sourceRefs() == null || request.sourceRefs().isBlank() ? "manual-entry" : request.sourceRefs())
                .build();

        PricingPromotionProposal saved = proposalRepository.save(proposal);
        auditEventService.log(organizationId, "CREATE", "PRICING_PROPOSAL", saved.getId(), storeId, actor, "Proposal created for SKU " + sku);
        return saved;
    }

    @Transactional
    public PricingPromotionProposal reviewProposal(Long proposalId, ReviewProposalRequest request, StoreAccessService.Scope scope, String actor) {
        PricingPromotionProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Proposal not found: " + proposalId));
        requireInScope(proposal, scope);

        String decision = request.decision().trim().toUpperCase();
        if (!decision.equals("APPROVE") && !decision.equals("REJECT")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Decision must be APPROVE or REJECT");
        }
        if (actor.equals(proposal.getCreatedBy())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Creator cannot review own proposal");
        }
        requireStatus(proposal, "PENDING_REVIEW");
        requireNotExpired(proposal);

        proposal.setStatus(decision.equals("APPROVE") ? "APPROVED" : "REJECTED");
        proposal.setReviewerUsername(actor);
        proposal.setReviewComment(request.reviewComment() == null || request.reviewComment().isBlank() ? "No comment provided." : request.reviewComment());
        proposal.setDecidedAt(LocalDateTime.now());
        PricingPromotionProposal saved = saveOrConflict(proposal);
        auditEventService.log(scope.organizationId(), "REVIEW", "PRICING_PROPOSAL", saved.getId(), saved.getStoreId(), actor, "Decision: " + saved.getStatus());
        return saved;
    }

    @Transactional
    public PricingPromotionProposal applyProposal(Long proposalId, StoreAccessService.Scope scope, String actor) {
        PricingPromotionProposal proposal = proposalRepository.findById(proposalId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Proposal not found: " + proposalId));
        requireInScope(proposal, scope);

        requireStatus(proposal, "APPROVED");
        requireNotExpired(proposal);
        // Rows created before these fields existed have nulls: fall back to the SKU and skip the price check.
        Product product = (proposal.getTargetProductId() != null
                ? productRepository.findByIdAndOrganizationId(proposal.getTargetProductId(), scope.organizationId())
                : productRepository.findByOrganizationIdAndSku(scope.organizationId(), proposal.getTargetSku()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Product no longer exists: " + proposal.getTargetSku()));
        if (!product.getSku().equals(proposal.getTargetSku())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Product SKU changed since the proposal was created");
        }
        if ("PROMOTION".equals(proposal.getProposalType())) {
            return startPromotion(proposal, product, actor);
        }
        BigDecimal oldPrice = product.getPrice();
        if (proposal.getBasePrice() != null && oldPrice.compareTo(proposal.getBasePrice()) != 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Price changed since the proposal was created, create a new proposal");
        }
        BigDecimal price = newPrice(product, proposal.getProposedValues());

        // ponytail: one price for the whole organization, not per store; per-store pricing needs its own table.
        product.setPrice(price);
        productRepository.save(product);
        proposal.setStatus("APPLIED");
        proposal.setAppliedAt(LocalDateTime.now());
        PricingPromotionProposal saved = saveOrConflict(proposal);
        auditEventService.log(product.getOrganizationId(), "APPLY", "PRICING_PROPOSAL", saved.getId(), saved.getStoreId(), actor,
                "Price of SKU " + saved.getTargetSku() + " changed " + oldPrice + " -> " + price);
        return saved;
    }

    /** A price change sets a new price, a promotion is a deal (mechanic), a discount or clearance takes a percent off. */
    private void requireTypeMatchesChange(String type, String proposedValues) {
        JsonNode values = json(proposedValues);
        String needed = switch (type) {
            case "PRICE_CHANGE" -> "newPrice";
            case "PROMOTION" -> "mechanic";
            default -> "discountPercent";
        };
        if (!values.hasNonNull(needed)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "PRICE_CHANGE needs newPrice, PROMOTION needs a mechanic, DISCOUNT and CLEARANCE need discountPercent");
        }
    }

    private JsonNode json(String proposedValues) {
        try {
            return objectMapper.readTree(proposedValues);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "proposedValues must be JSON");
        }
    }

    /** Turns an approved promotion into a deal running in the proposal's store. The shelf price does not change. */
    private PricingPromotionProposal startPromotion(PricingPromotionProposal proposal, Product product, String actor) {
        PromotionDeal deal = PromotionDeal.parse(json(proposal.getProposedValues()));
        if (deal.endDate().isBefore(LocalDate.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The promotion's dates have passed, create a new proposal");
        }
        deal.requireRealSaving(product.getPrice(), HttpStatus.CONFLICT); // the shelf price may have changed since review
        // One deal per product and store at a time, so a shopper never meets two stacked offers.
        if (promotionRepository.existsByStoreIdAndProductIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(
                proposal.getStoreId(), product.getId(), deal.endDate(), deal.startDate())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This product already has a promotion in this store on some of those days");
        }
        promotionRepository.save(Promotion.builder()
                .storeId(proposal.getStoreId())
                .productId(product.getId())
                .proposalId(proposal.getId())
                .mechanic(deal.mechanic())
                .label(deal.label())
                .terms(proposal.getProposedValues())
                .startDate(deal.startDate())
                .endDate(deal.endDate())
                .createdBy(actor)
                .build());
        proposal.setStatus("APPLIED");
        proposal.setAppliedAt(LocalDateTime.now());
        PricingPromotionProposal saved = saveOrConflict(proposal);
        auditEventService.log(product.getOrganizationId(), "APPLY", "PRICING_PROPOSAL", saved.getId(), saved.getStoreId(), actor,
                "Promotion '" + deal.label() + "' on SKU " + saved.getTargetSku() + " from " + deal.startDate() + " to " + deal.endDate());
        return saved;
    }

    /** Promotions of a store that are running, coming up, or ended in the last 30 days, priced at today's shelf price. */
    public List<Map<String, Object>> listPromotions(Long storeId) {
        LocalDate today = LocalDate.now();
        List<Promotion> promotions = promotionRepository.findByStoreIdAndEndDateGreaterThanEqualOrderByStartDateAsc(storeId, today.minusDays(30));
        Map<Long, Product> products = productRepository.findAllById(promotions.stream().map(Promotion::getProductId).toList()).stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, p -> p));
        return promotions.stream().map(promotion -> {
            Product product = products.get(promotion.getProductId());
            PromotionDeal deal = PromotionDeal.parse(json(promotion.getTerms()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", promotion.getId());
            row.put("proposalId", promotion.getProposalId());
            row.put("productId", promotion.getProductId());
            row.put("sku", product != null ? product.getSku() : null);
            row.put("name", product != null ? product.getName() : null);
            row.put("mechanic", promotion.getMechanic());
            row.put("label", promotion.getLabel());
            row.put("startDate", promotion.getStartDate().toString());
            row.put("endDate", promotion.getEndDate().toString());
            row.put("status", today.isBefore(promotion.getStartDate()) ? "UPCOMING" : today.isAfter(promotion.getEndDate()) ? "ENDED" : "ACTIVE");
            if (product != null) {
                row.put("shelfPrice", product.getPrice());
                row.put("effectiveUnitPrice", deal.effectiveUnitPrice(product.getPrice()));
                row.put("savingPercent", deal.savingPercent(product.getPrice()));
            }
            return row;
        }).sorted(java.util.Comparator.comparingInt(row -> List.of("ACTIVE", "UPCOMING", "ENDED").indexOf((String) row.get("status")))).toList();
    }

    // Accepts {"newPrice": x} or {"discountPercent": p}; result must differ from current price and fit numeric(10,2).
    private BigDecimal newPrice(Product product, String proposedValues) {
        JsonNode values;
        try {
            values = objectMapper.readTree(proposedValues);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "proposedValues must be JSON");
        }
        BigDecimal price;
        if (values.hasNonNull("newPrice")) {
            price = values.get("newPrice").decimalValue();
        } else if (values.hasNonNull("discountPercent")) {
            BigDecimal pct = values.get("discountPercent").decimalValue();
            if (pct.signum() <= 0 || pct.compareTo(HUNDRED) >= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "discountPercent must be between 0 and 100");
            }
            price = product.getPrice().multiply(HUNDRED.subtract(pct)).divide(HUNDRED);
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "proposedValues needs newPrice or discountPercent");
        }
        price = price.setScale(2, RoundingMode.HALF_UP);
        if (price.signum() <= 0 || price.compareTo(MAX_PRICE) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New price out of range");
        }
        if (price.compareTo(product.getPrice()) == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New price equals current price");
        }
        return price;
    }

    private PricingPromotionProposal saveOrConflict(PricingPromotionProposal proposal) {
        try {
            return proposalRepository.saveAndFlush(proposal);
        } catch (ObjectOptimisticLockingFailureException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Proposal was changed by someone else, reload and retry");
        }
    }

    private void requireStatus(PricingPromotionProposal proposal, String status) {
        if (!status.equals(proposal.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Proposal is " + proposal.getStatus() + ", expected " + status);
        }
    }

    private void requireNotExpired(PricingPromotionProposal proposal) {
        if (proposal.getExpiresAt() != null && LocalDateTime.now().isAfter(proposal.getExpiresAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Proposal expired at " + proposal.getExpiresAt());
        }
    }

    private void requireInScope(PricingPromotionProposal proposal, StoreAccessService.Scope scope) {
        if (!scope.storeIds().contains(proposal.getStoreId())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Proposal not found: " + proposal.getId());
        }
    }

    private String normalizeProposalType(String proposalType) {
        String normalized = proposalType.trim().toUpperCase();
        return switch (normalized) {
            case "PRICE_CHANGE", "PRICE_ADJUSTMENT", "PRICE" -> "PRICE_CHANGE";
            case "DISCOUNT" -> "DISCOUNT";
            case "PROMOTION" -> "PROMOTION";
            case "CLEARANCE" -> "CLEARANCE";
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "proposalType must be PRICE_CHANGE, DISCOUNT, PROMOTION or CLEARANCE");
        };
    }
}
