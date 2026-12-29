package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.entity.OrderLine;
import com.example.springbootpostgresapi.entity.Product;
import com.example.springbootpostgresapi.entity.ReturnLine;
import com.example.springbootpostgresapi.entity.StockSnapshot;
import com.example.springbootpostgresapi.entity.Store;
import com.example.springbootpostgresapi.repository.OrderLineRepository;
import com.example.springbootpostgresapi.repository.ProductRepository;
import com.example.springbootpostgresapi.repository.ReturnLineRepository;
import com.example.springbootpostgresapi.repository.StockSnapshotRepository;
import com.example.springbootpostgresapi.repository.StoreRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class InventoryService {

    private final StoreRepository storeRepository;
    private final ProductRepository productRepository;
    private final StockSnapshotRepository stockSnapshotRepository;
    private final OrderLineRepository orderLineRepository;
    private final ReturnLineRepository returnLineRepository;
    private final com.example.springbootpostgresapi.repository.PromotionRepository promotionRepository;

    private static final int MAX_DETAIL_ROWS = 200;

    private static final int STALE_AFTER_DAYS = 1;

    public Map<String, Object> getStoreReconciliation(Long storeId, LocalDate date) {
        return reconcile(storeId, date, false);
    }

    /** One day with the formula's parts and the products whose own numbers do not add up. */
    public Map<String, Object> getStoreReconciliationDetail(Long storeId, LocalDate date) {
        return reconcile(storeId, date, true);
    }

    private Map<String, Object> reconcile(Long storeId, LocalDate date, boolean withProducts) {
        Store store = requireStore(storeId);
        LocalDate businessDate = date != null ? date : LocalDate.now();

        List<StockSnapshot> sod = stockSnapshotRepository.findByStoreIdAndBusinessDateAndSnapshotType(storeId, businessDate, "SOD");
        List<StockSnapshot> eod = stockSnapshotRepository.findByStoreIdAndBusinessDateAndSnapshotType(storeId, businessDate, "EOD");
        List<StockSnapshot> previousEod = stockSnapshotRepository.findByStoreIdAndBusinessDateAndSnapshotType(storeId, businessDate.minusDays(1), "EOD");

        Map<String, Object> reconciliation = new LinkedHashMap<>();
        reconciliation.put("storeId", store.getId());
        reconciliation.put("storeCode", store.getStoreCode());
        reconciliation.put("businessDate", businessDate.toString());

        // Without both snapshots there is nothing to compare. Say so instead of reporting zeros as a clean day.
        if (sod.isEmpty() || eod.isEmpty()) {
            reconciliation.put("expectedEodBal", null);
            reconciliation.put("balVariance", null);
            reconciliation.put("racVariance", null);
            reconciliation.put("overnightGap", null);
            reconciliation.put("status", "NO_DATA");
            reconciliation.put("asOf", null);
            return reconciliation;
        }

        DayActivity activity = dayActivity(storeId, businessDate);
        int sodBal = sod.stream().mapToInt(StockSnapshot::getBal).sum();
        int eodBal = eod.stream().mapToInt(StockSnapshot::getBal).sum();
        int sodRac = sod.stream().mapToInt(StockSnapshot::getRac).sum();
        int eodRac = eod.stream().mapToInt(StockSnapshot::getRac).sum();
        int confirmed = total(activity.confirmed());
        int customerCancelled = total(activity.customerCancelled());
        int goodMoved = total(activity.goodMoved());
        int received = total(activity.received());
        int badSent = total(activity.badSent());

        int expectedEodBal = sodBal - confirmed + customerCancelled + goodMoved;
        int expectedEodRac = sodRac + received - goodMoved - badSent;
        int balVariance = eodBal - expectedEodBal;
        int racVariance = eodRac - expectedEodRac;

        reconciliation.put("expectedEodBal", expectedEodBal);
        reconciliation.put("balVariance", balVariance);
        reconciliation.put("racVariance", racVariance);
        reconciliation.put("overnightGap", previousEod.isEmpty() ? null
                : sodBal - previousEod.stream().mapToInt(StockSnapshot::getBal).sum());
        reconciliation.put("status", balVariance == 0 && racVariance == 0 ? "OK" : "VARIANCE");
        reconciliation.put("asOf", eod.stream().map(StockSnapshot::getAsOf).max(Comparator.naturalOrder()).map(LocalDateTime::toString).orElse(null));

        Map<String, Object> components = new LinkedHashMap<>();
        components.put("sodBal", sodBal);
        components.put("confirmed", confirmed);
        components.put("customerCancelled", customerCancelled);
        components.put("goodReturnsMoved", goodMoved);
        components.put("eodBal", eodBal);
        components.put("sodRac", sodRac);
        components.put("returnsReceived", received);
        components.put("badReturnsSent", badSent);
        components.put("expectedEodRac", expectedEodRac);
        components.put("eodRac", eodRac);
        reconciliation.put("components", components);

        if (withProducts) {
            reconciliation.put("products", productsOffBalance(sod, eod, activity));
        }
        return reconciliation;
    }

    /** The day's activity per product id: what the formula adds and subtracts. */
    private record DayActivity(Map<Long, Integer> confirmed, Map<Long, Integer> customerCancelled, Map<Long, Integer> goodMoved,
                               Map<Long, Integer> received, Map<Long, Integer> badSent) {}

    private DayActivity dayActivity(Long storeId, LocalDate businessDate) {
        LocalDateTime from = businessDate.atStartOfDay();
        LocalDateTime to = businessDate.atTime(LocalTime.MAX);
        Map<Long, Integer> confirmed = byProduct(orderLineRepository.findByStoreIdAndConfirmedAtBetween(storeId, from, to).stream(),
                line -> line.getProduct().getId(), line -> Math.max(line.getQtyConfirmed(), 0));
        // Only customer cancels made after the store confirmed add stock back.
        Map<Long, Integer> cancelled = byProduct(orderLineRepository.findByStoreIdAndCancelledAtBetween(storeId, from, to).stream()
                        .filter(line -> "CUSTOMER".equals(line.getCancelReason()))
                        .filter(line -> line.getConfirmedAt() != null && !line.getCancelledAt().isBefore(line.getConfirmedAt())),
                line -> line.getProduct().getId(), line -> Math.max(line.getQtyCancelled(), 0));
        List<ReturnLine> returns = returnLineRepository.findByStoreId(storeId);
        Map<Long, Integer> goodMoved = byProduct(returns.stream()
                        .filter(line -> "03".equals(line.getReturnCode()) && line.getMovedToBalAt() != null)
                        .filter(line -> line.getMovedToBalAt().toLocalDate().equals(businessDate)),
                line -> line.getProduct().getId(), ReturnLine::getQty);
        Map<Long, Integer> received = byProduct(returnLineRepository.findByStoreIdAndReceivedAtBetween(storeId, from, to).stream(),
                line -> line.getProduct().getId(), ReturnLine::getQty);
        Map<Long, Integer> badSent = byProduct(returns.stream()
                        .filter(line -> "09".equals(line.getReturnCode()) && line.getSentToVendorAt() != null)
                        .filter(line -> line.getSentToVendorAt().toLocalDate().equals(businessDate)),
                line -> line.getProduct().getId(), ReturnLine::getQty);
        return new DayActivity(confirmed, cancelled, goodMoved, received, badSent);
    }

    private static <T> Map<Long, Integer> byProduct(java.util.stream.Stream<T> lines, java.util.function.Function<T, Long> product,
                                                   java.util.function.ToIntFunction<T> qty) {
        return lines.collect(Collectors.groupingBy(product, Collectors.summingInt(qty)));
    }

    private static int total(Map<Long, Integer> byProduct) {
        return byProduct.values().stream().mapToInt(Integer::intValue).sum();
    }

    /**
     * Products whose own start, activity and end do not add up, largest loss first. A product with a snapshot
     * on one side only is listed as missing data, never counted as zero.
     */
    private List<Map<String, Object>> productsOffBalance(List<StockSnapshot> sod, List<StockSnapshot> eod, DayActivity activity) {
        Map<Long, StockSnapshot> start = sod.stream().collect(Collectors.toMap(s -> s.getProduct().getId(), s -> s, (a, b) -> a));
        Map<Long, StockSnapshot> end = eod.stream().collect(Collectors.toMap(s -> s.getProduct().getId(), s -> s, (a, b) -> a));
        java.util.Set<Long> ids = new java.util.HashSet<>(start.keySet());
        ids.addAll(end.keySet());
        Map<Long, Product> products = productRepository.findAllById(ids).stream().collect(Collectors.toMap(Product::getId, p -> p));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long id : ids) {
            StockSnapshot s = start.get(id);
            StockSnapshot e = end.get(id);
            int confirmed = activity.confirmed().getOrDefault(id, 0);
            int cancelled = activity.customerCancelled().getOrDefault(id, 0);
            int goodMoved = activity.goodMoved().getOrDefault(id, 0);
            int received = activity.received().getOrDefault(id, 0);
            int badSent = activity.badSent().getOrDefault(id, 0);
            Product product = products.get(id);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("productId", id);
            row.put("sku", product != null ? product.getSku() : null);
            row.put("name", product != null ? product.getName() : null);
            row.put("confirmed", confirmed);
            row.put("customerCancelled", cancelled);
            row.put("goodReturnsMoved", goodMoved);
            row.put("returnsReceived", received);
            row.put("badReturnsSent", badSent);
            if (s == null || e == null) {
                row.put("missing", s == null ? "SOD" : "EOD");
                row.put("sodBal", s == null ? null : s.getBal());
                row.put("eodBal", e == null ? null : e.getBal());
                row.put("expectedEodBal", null);
                row.put("balVariance", null);
                row.put("racVariance", null);
                rows.add(row);
                continue;
            }
            int expectedBal = s.getBal() - confirmed + cancelled + goodMoved;
            int expectedRac = s.getRac() + received - goodMoved - badSent;
            int balVariance = e.getBal() - expectedBal;
            int racVariance = e.getRac() - expectedRac;
            if (balVariance == 0 && racVariance == 0) {
                continue;
            }
            row.put("missing", null);
            row.put("sodBal", s.getBal());
            row.put("expectedEodBal", expectedBal);
            row.put("eodBal", e.getBal());
            row.put("balVariance", balVariance);
            row.put("sodRac", s.getRac());
            row.put("expectedEodRac", expectedRac);
            row.put("eodRac", e.getRac());
            row.put("racVariance", racVariance);
            rows.add(row);
        }
        // Largest loss first, then returns differences, missing data last.
        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> r.get("balVariance") == null ? Integer.MAX_VALUE : (Integer) r.get("balVariance"))
                .thenComparingInt(r -> r.get("racVariance") == null ? 0 : -Math.abs((Integer) r.get("racVariance"))));
        return rows.size() > MAX_DETAIL_ROWS ? rows.subList(0, MAX_DETAIL_ROWS) : rows;
    }

    public List<Map<String, Object>> getFulfillmentIssues(Long storeId, LocalDate from, LocalDate to) {
        LocalDate start = from != null ? from : LocalDate.now().minusDays(7);
        LocalDate end = to != null ? to : LocalDate.now();

        List<Map<String, Object>> issues = new ArrayList<>();

        List<OrderLine> notFoundLines = orderLineRepository.findByStoreId(storeId).stream()
                .filter(line -> line.getStatus() != null && line.getStatus().equals("NOT_FOUND"))
                .filter(line -> line.getCancelledAt() != null)
                .filter(line -> !line.getCancelledAt().toLocalDate().isBefore(start)
                        && !line.getCancelledAt().toLocalDate().isAfter(end))
                .toList();

        if (!notFoundLines.isEmpty()) {
            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("storeId", storeId);
            issue.put("issueType", "NOT_FOUND");
            issue.put("count", notFoundLines.size());
            issue.put("from", start.toString());
            issue.put("to", end.toString());
            issues.add(issue);
        }

        List<ReturnLine> staleGoodReturns = returnLineRepository.findByStoreId(storeId).stream()
                .filter(line -> "03".equals(line.getReturnCode()))
                .filter(line -> line.getMovedToBalAt() == null)
                .filter(line -> line.getReceivedAt() != null)
                .filter(line -> line.getReceivedAt().toLocalDate().isBefore(LocalDate.now().minusDays(2)))
                .toList();

        if (!staleGoodReturns.isEmpty()) {
            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("storeId", storeId);
            issue.put("issueType", "GOOD_RETURN_STALE");
            issue.put("count", staleGoodReturns.size());
            issue.put("from", start.toString());
            issue.put("to", end.toString());
            issues.add(issue);
        }

        return issues;
    }

    // ponytail: loads every snapshot of the store and picks the newest per product in memory.
    // Replace with a "latest per product" query when a store holds more than a few thousand snapshots.
    public List<Map<String, Object>> getLowStock(Long storeId) {
        List<StockSnapshot> latestSnapshots = stockSnapshotRepository.findByStoreId(storeId).stream()
                .collect(Collectors.groupingBy(snapshot -> snapshot.getProduct().getId(), Collectors.maxBy(
                        Comparator.comparing(StockSnapshot::getBusinessDate).thenComparing(StockSnapshot::getAsOf))))
                .values()
                .stream()
                .filter(OptionalHelper::isPresent)
                .map(optional -> optional.get())
                .toList();

        List<Map<String, Object>> lowStock = new ArrayList<>();
        for (StockSnapshot snapshot : latestSnapshots) {
            Product product = snapshot.getProduct();
            int available = Math.max(snapshot.getBal() - snapshot.getHeld(), 0);
            int threshold = product.getDefaultReorderThreshold() > 0 ? product.getDefaultReorderThreshold() : 5;
            if (available <= threshold || available <= 0) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("productId", product.getId());
                item.put("sku", product.getSku());
                item.put("name", product.getName());
                item.put("available", available);
                item.put("storeId", storeId);
                item.put("status", available <= 0 ? "OUT_OF_STOCK" : "AT_RISK");
                item.put("absent", snapshot.getAbsent());
                item.put("asOf", snapshot.getAsOf().toString());
                item.put("dataStatus", dataStatus(snapshot));
                lowStock.add(item);
            }
        }
        return lowStock;
    }

    /** A product of the store's own organization, by SKU as stored (upper case). */
    public java.util.Optional<Long> findProductId(Long storeId, String sku) {
        return productRepository.findByOrganizationIdAndSku(requireStore(storeId).getOrganizationId(), sku).map(Product::getId);
    }

    public Map<String, Object> getProductDetails(Long productId, Long storeId) {
        Product product = productRepository.findByIdAndOrganizationId(productId, requireStore(storeId).getOrganizationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found: " + productId));

        StockSnapshot snapshot = latestSnapshot(storeId, productId);
        Integer available = snapshot != null ? Math.max(snapshot.getBal() - snapshot.getHeld(), 0) : null;
        int hold = orderLineRepository.findByStoreId(storeId).stream()
                .filter(line -> productId.equals(line.getProduct().getId()))
                .filter(line -> "CONFIRMED".equals(line.getStatus()) || "PARTIALLY_CONFIRMED".equals(line.getStatus()))
                .mapToInt(line -> Math.max(line.getQtyConfirmed() - line.getQtyCancelled() - line.getQtyShipped(), 0))
                .sum();
        int goodReturn = returnLineRepository.findByStoreId(storeId).stream()
                .filter(line -> productId.equals(line.getProduct().getId()))
                .filter(line -> "03".equals(line.getReturnCode()))
                .filter(line -> line.getMovedToBalAt() == null) // good return = code 03 not yet moved back to stock
                .mapToInt(ReturnLine::getQty)
                .sum();
        int unavailable = returnLineRepository.findByStoreId(storeId).stream()
                .filter(line -> productId.equals(line.getProduct().getId()))
                .filter(line -> "09".equals(line.getReturnCode()))
                .filter(line -> line.getSentToVendorAt() == null) // bad return = code 09 not yet sent to the vendor
                .mapToInt(ReturnLine::getQty)
                .sum();

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("productId", product.getId());
        details.put("sku", product.getSku());
        details.put("name", product.getName());
        details.put("available", available);
        details.put("inCheckout", snapshot != null ? snapshot.getHeld() : null);
        details.put("hold", hold);
        details.put("goodReturn", goodReturn);
        details.put("unavailable", unavailable);
        details.put("storeId", storeId);
        details.put("absent", snapshot != null && snapshot.getAbsent());
        details.put("asOf", snapshot != null ? snapshot.getAsOf().toString() : null);
        details.put("dataStatus", dataStatus(snapshot));
        LocalDate today = LocalDate.now();
        details.put("promotion", promotionRepository
                .findFirstByStoreIdAndProductIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(storeId, productId, today, today)
                .map(p -> Map.of("label", p.getLabel(), "endDate", p.getEndDate().toString()))
                .orElse(null));
        return details;
    }

    private Store requireStore(Long storeId) {
        return storeRepository.findById(storeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Store not found: " + storeId));
    }

    /** Freshness of the newest snapshot of the whole store. */
    public String storeDataStatus(Long storeId) {
        return dataStatus(stockSnapshotRepository.findByStoreId(storeId).stream()
                .max(Comparator.comparing(StockSnapshot::getBusinessDate)).orElse(null));
    }

    /** NO_DATA: no snapshot. STALE: newest snapshot is older than yesterday. FRESH otherwise. */
    public static String dataStatus(StockSnapshot snapshot) {
        if (snapshot == null) {
            return "NO_DATA";
        }
        return snapshot.getBusinessDate().isBefore(LocalDate.now().minusDays(STALE_AFTER_DAYS)) ? "STALE" : "FRESH";
    }

    private StockSnapshot latestSnapshot(Long storeId, Long productId) {
        return stockSnapshotRepository.findByStoreIdAndProductId(storeId, productId).stream()
                .sorted(Comparator.comparing(StockSnapshot::getBusinessDate).thenComparing(StockSnapshot::getAsOf).reversed())
                .findFirst()
                .orElse(null);
    }

    private static final class OptionalHelper {
        private OptionalHelper() {
        }

        private static boolean isPresent(java.util.Optional<?> optional) {
            return optional.isPresent();
        }
    }
}
