package com.example.springbootpostgresapi.service;

import com.example.springbootpostgresapi.dto.ActivityImportRequest;
import com.example.springbootpostgresapi.dto.ActivityImportRequest.OrderRow;
import com.example.springbootpostgresapi.dto.ActivityImportRequest.ReturnRow;
import com.example.springbootpostgresapi.entity.OrderLine;
import com.example.springbootpostgresapi.entity.Product;
import com.example.springbootpostgresapi.entity.ReturnLine;
import com.example.springbootpostgresapi.repository.OrderLineRepository;
import com.example.springbootpostgresapi.repository.ProductRepository;
import com.example.springbootpostgresapi.repository.ReturnLineRepository;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Daily order and return files. A line is added the first time it is seen and moved forward by later files
 * (confirmed, cancelled, shipped; moved to stock, sent to the vendor). What is already recorded cannot be changed,
 * because reconciliation of past days is worked out from it. One bad line refuses the whole file: skipping a sale
 * would show up later as missing stock.
 */
@Service
@RequiredArgsConstructor
public class ActivityImportService {

    private final InventoryImportService inventoryImportService;
    private final ProductRepository productRepository;
    private final OrderLineRepository orderLineRepository;
    private final ReturnLineRepository returnLineRepository;

    @Transactional
    public Map<String, Object> importOrders(ActivityImportRequest<OrderRow> request, Long organizationId, String actor) {
        InventoryImportService.FileHeader file = inventoryImportService.openFile(organizationId, request.storeId(), "ORDERS", request.asOf(), request.fileName());
        List<OrderRow> rows = request.rows();
        requireUnique(rows, row -> label(row.orderId(), row.lineNo()));
        Map<String, Product> products = productsBySku(organizationId, rows.stream().map(row -> sku(row.sku())).collect(Collectors.toSet()));
        Map<String, OrderLine> existing = orderLineRepository.findByStoreIdAndOrderIdIn(file.store().getId(),
                        rows.stream().map(row -> row.orderId().trim()).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(line -> label(line.getOrderId(), line.getLineNo()), Function.identity()));

        List<OrderLine> lines = new ArrayList<>();
        for (OrderRow row : rows) {
            String label = label(row.orderId(), row.lineNo());
            Line at = new Line("Order " + label, file.asOf().atTime(LocalTime.MAX));
            OrderLine next = OrderLine.builder()
                    .orderId(row.orderId().trim()).lineNo(row.lineNo()).store(file.store()).product(products.get(sku(row.sku())))
                    .qtyOrdered(row.qtyOrdered()).qtyConfirmed(row.qtyConfirmed()).qtyCancelled(row.qtyCancelled()).qtyShipped(row.qtyShipped())
                    .cancelReason(blankToNull(row.cancelReason())).fulfilledFrom("STORE")
                    .createdAt(at.time("created_at", row.createdAt()))
                    .confirmedAt(at.time("confirmed_at", row.confirmedAt()))
                    .cancelledAt(at.time("cancelled_at", row.cancelledAt()))
                    .shippedAt(at.time("shipped_at", row.shippedAt()))
                    .build();
            checkOrder(at, next);
            next.setStatus(orderStatus(next));

            OrderLine old = existing.get(label);
            if (old != null) {
                at.unchanged("sku", old.getProduct().getId(), next.getProduct().getId());
                at.unchanged("qty_ordered", old.getQtyOrdered(), next.getQtyOrdered());
                at.unchanged("created_at", old.getCreatedAt(), next.getCreatedAt());
                if (old.getConfirmedAt() != null) {
                    at.unchanged("confirmed_at", old.getConfirmedAt(), next.getConfirmedAt());
                    at.unchanged("qty_confirmed", old.getQtyConfirmed(), next.getQtyConfirmed());
                }
                if (old.getCancelledAt() != null) {
                    at.unchanged("cancelled_at", old.getCancelledAt(), next.getCancelledAt());
                    at.unchanged("qty_cancelled", old.getQtyCancelled(), next.getQtyCancelled());
                    at.unchanged("cancel_reason", old.getCancelReason(), next.getCancelReason());
                }
                if (next.getQtyShipped() < old.getQtyShipped()) { // more may ship later, never less
                    at.unchanged("qty_shipped", old.getQtyShipped(), next.getQtyShipped());
                }
                next.setId(old.getId());
                next.setFulfilledFrom(old.getFulfilledFrom());
            }
            lines.add(next);
        }
        Map<String, Object> result = inventoryImportService.recordActivityFile(file, rows.toString(), rows.size(), actor);
        orderLineRepository.saveAllAndFlush(lines);
        return counted(result, rows.size(), existing.keySet(), rows.stream().map(row -> label(row.orderId(), row.lineNo())).toList());
    }

    @Transactional
    public Map<String, Object> importReturns(ActivityImportRequest<ReturnRow> request, Long organizationId, String actor) {
        InventoryImportService.FileHeader file = inventoryImportService.openFile(organizationId, request.storeId(), "RETURNS", request.asOf(), request.fileName());
        List<ReturnRow> rows = request.rows();
        requireUnique(rows, row -> label(row.returnId(), row.lineNo()));
        Map<String, Product> products = productsBySku(organizationId, rows.stream().map(row -> sku(row.sku())).collect(Collectors.toSet()));
        Map<String, ReturnLine> existing = returnLineRepository.findByStoreIdAndReturnIdIn(file.store().getId(),
                        rows.stream().map(row -> row.returnId().trim()).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(line -> label(line.getReturnId(), line.getLineNo()), Function.identity()));

        List<ReturnLine> lines = new ArrayList<>();
        for (ReturnRow row : rows) {
            String label = label(row.returnId(), row.lineNo());
            Line at = new Line("Return " + label, file.asOf().atTime(LocalTime.MAX));
            ReturnLine next = ReturnLine.builder()
                    .returnId(row.returnId().trim()).lineNo(row.lineNo()).store(file.store()).product(products.get(sku(row.sku())))
                    .qty(row.qty()).returnCode(row.returnCode().trim()).sourceOrderId(blankToNull(row.sourceOrderId()))
                    .receivedAt(at.time("received_at", row.receivedAt()))
                    .movedToBalAt(at.time("moved_to_bal_at", row.movedToBalAt()))
                    .sentToVendorAt(at.time("sent_to_vendor_at", row.sentToVendorAt()))
                    .build();
            checkReturn(at, next);

            ReturnLine old = existing.get(label);
            if (old != null) {
                at.unchanged("sku", old.getProduct().getId(), next.getProduct().getId());
                at.unchanged("qty", old.getQty(), next.getQty());
                at.unchanged("return_code", old.getReturnCode(), next.getReturnCode());
                at.unchanged("received_at", old.getReceivedAt(), next.getReceivedAt());
                if (old.getMovedToBalAt() != null) {
                    at.unchanged("moved_to_bal_at", old.getMovedToBalAt(), next.getMovedToBalAt());
                }
                if (old.getSentToVendorAt() != null) {
                    at.unchanged("sent_to_vendor_at", old.getSentToVendorAt(), next.getSentToVendorAt());
                }
                next.setId(old.getId());
                if (next.getSourceOrderId() == null) {
                    next.setSourceOrderId(old.getSourceOrderId());
                }
            }
            lines.add(next);
        }
        Map<String, Object> result = inventoryImportService.recordActivityFile(file, rows.toString(), rows.size(), actor);
        returnLineRepository.saveAllAndFlush(lines);
        return counted(result, rows.size(), existing.keySet(), rows.stream().map(row -> label(row.returnId(), row.lineNo())).toList());
    }

    private void checkOrder(Line at, OrderLine o) {
        at.require(o.getCreatedAt() != null, "created_at is required");
        at.require(o.getQtyConfirmed() <= o.getQtyOrdered(), "qty_confirmed (" + o.getQtyConfirmed() + ") is more than qty_ordered (" + o.getQtyOrdered() + ")");
        at.require((o.getQtyConfirmed() > 0) == (o.getConfirmedAt() != null), "confirmed_at must be filled exactly when qty_confirmed is above 0");

        String reason = o.getCancelReason();
        at.require(reason == null || Set.of("CUSTOMER", "NOT_FOUND").contains(reason), "cancel_reason must be CUSTOMER or NOT_FOUND");
        at.require((reason != null) == (o.getCancelledAt() != null), "cancel_reason and cancelled_at go together");
        at.require(o.getQtyCancelled() == 0 || reason != null, "qty_cancelled needs a cancel_reason and cancelled_at");
        at.require(!"CUSTOMER".equals(reason) || o.getQtyCancelled() > 0, "a CUSTOMER cancel needs qty_cancelled above 0");
        int cancellable = o.getQtyConfirmed() > 0 ? o.getQtyConfirmed() : o.getQtyOrdered();
        at.require(o.getQtyCancelled() <= cancellable, "qty_cancelled (" + o.getQtyCancelled() + ") is more than the " + cancellable + " that could be cancelled");

        int shippable = Math.max(o.getQtyConfirmed() - o.getQtyCancelled(), 0);
        at.require(o.getQtyShipped() <= shippable, "qty_shipped (" + o.getQtyShipped() + ") is more than the " + shippable + " confirmed and not cancelled");
        at.require((o.getQtyShipped() > 0) == (o.getShippedAt() != null), "shipped_at must be filled exactly when qty_shipped is above 0");

        at.notBefore("confirmed_at", o.getConfirmedAt(), "created_at", o.getCreatedAt());
        at.notBefore("cancelled_at", o.getCancelledAt(), "created_at", o.getCreatedAt());
        at.notBefore("cancelled_at", o.getCancelledAt(), "confirmed_at", o.getConfirmedAt());
        at.notBefore("shipped_at", o.getShippedAt(), "confirmed_at", o.getConfirmedAt());
    }

    /** Worked out from the quantities, so a file cannot contradict itself. */
    private static String orderStatus(OrderLine o) {
        if (o.getQtyConfirmed() == 0) {
            return "NOT_FOUND".equals(o.getCancelReason()) ? "NOT_FOUND" : o.getQtyCancelled() > 0 ? "CANCELLED" : "CREATED";
        }
        int toShip = o.getQtyConfirmed() - o.getQtyCancelled();
        if (toShip == 0) {
            return "CANCELLED";
        }
        if (o.getQtyShipped() == toShip) {
            return "SHIPPED";
        }
        return o.getQtyConfirmed() < o.getQtyOrdered() ? "PARTIALLY_CONFIRMED" : "CONFIRMED";
    }

    private void checkReturn(Line at, ReturnLine r) {
        at.require(r.getReceivedAt() != null, "received_at is required");
        at.require(Set.of("03", "09").contains(r.getReturnCode()), "return_code must be 03 (good) or 09 (bad)");
        at.require(r.getMovedToBalAt() == null || "03".equals(r.getReturnCode()), "moved_to_bal_at is only for good returns (03)");
        at.require(r.getSentToVendorAt() == null || "09".equals(r.getReturnCode()), "sent_to_vendor_at is only for bad returns (09)");
        at.notBefore("moved_to_bal_at", r.getMovedToBalAt(), "received_at", r.getReceivedAt());
        at.notBefore("sent_to_vendor_at", r.getSentToVendorAt(), "received_at", r.getReceivedAt());
    }

    /** One line of the file: its name for messages, and the last moment its file may speak about. */
    private record Line(String name, LocalDateTime endOfFileDay) {

        LocalDateTime time(String field, String value) {
            if (value == null || value.isBlank()) {
                return null;
            }
            LocalDateTime time;
            try {
                time = LocalDateTime.parse(value.trim().replace(' ', 'T'));
            } catch (DateTimeParseException e) {
                throw bad(field + " must look like 2026-12-12 09:10");
            }
            require(!time.isAfter(endOfFileDay), field + " (" + value.trim() + ") is after the file's date");
            return time;
        }

        void notBefore(String field, LocalDateTime value, String otherField, LocalDateTime other) {
            require(value == null || other == null || !value.isBefore(other), field + " is before " + otherField);
        }

        void require(boolean ok, String message) {
            if (!ok) {
                throw bad(message);
            }
        }

        void unchanged(String field, Object recorded, Object sent) {
            if (!Objects.equals(recorded, sent)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, name + ": " + field + " is already recorded"
                        + ("sku".equals(field) ? " for another product" : " as " + recorded) + " and cannot change");
            }
        }

        private ResponseStatusException bad(String message) {
            return new ResponseStatusException(HttpStatus.BAD_REQUEST, name + ": " + message);
        }
    }

    private Map<String, Product> productsBySku(Long organizationId, Set<String> skus) {
        Map<String, Product> products = productRepository.findByOrganizationIdOrderById(organizationId).stream()
                .collect(Collectors.toMap(product -> product.getSku().toUpperCase(), Function.identity(), (first, twin) -> first));
        List<String> unknown = skus.stream().filter(sku -> !products.containsKey(sku)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown SKUs: " + String.join(", ", unknown.subList(0, Math.min(5, unknown.size())))
                    + (unknown.size() > 5 ? " and " + (unknown.size() - 5) + " more" : "") + ". Nothing was imported");
        }
        return products;
    }

    private static <T> void requireUnique(List<T> rows, Function<T, String> label) {
        Set<String> seen = new java.util.HashSet<>();
        for (T row : rows) {
            if (!seen.add(label.apply(row))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label.apply(row) + " is in the file twice");
            }
        }
    }

    private static Map<String, Object> counted(Map<String, Object> result, int rows, Set<String> existing, List<String> labels) {
        long updated = labels.stream().filter(existing::contains).count();
        result.put("created", rows - updated);
        result.put("updated", updated);
        return result;
    }

    private static String label(String id, Integer lineNo) {
        return id.trim() + " line " + lineNo;
    }

    private static String sku(String sku) {
        return sku.trim().toUpperCase();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
