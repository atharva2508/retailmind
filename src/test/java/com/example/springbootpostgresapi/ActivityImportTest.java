package com.example.springbootpostgresapi;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Daily order and return files: what they store, what they refuse, and that a later file cannot rewrite history. */
@SpringBootTest
@AutoConfigureMockMvc
class ActivityImportTest {

    private static final String ORDERS = "/api/admin/order-imports";
    private static final String RETURNS = "/api/admin/return-imports";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void uploadedOrdersAndReturnsExplainTheDaysStock() throws Exception {
        LocalDate day = LocalDate.now().minusDays(15);
        snapshot(day, "SOD", 20);
        snapshot(day, "EOD", 16);
        reconciliation(day).andExpect(jsonPath("$.status", is("VARIANCE")));

        // 5 confirmed, 1 of them cancelled by the customer afterwards: 20 - 5 + 1 = 16.
        Map<String, Object> order = order("EXPLAIN-1", day, 5, 5);
        order.put("qtyCancelled", 1);
        order.put("cancelReason", "CUSTOMER");
        order.put("cancelledAt", day + " 12:00");
        send(ORDERS, "ORDERS", day, order).andExpect(status().isOk())
                .andExpect(jsonPath("$.rowCount", is(1))).andExpect(jsonPath("$.created", is(1))).andExpect(jsonPath("$.updated", is(0)));
        Map<String, Object> damaged = returned("EXPLAIN-R1", day, "09");
        damaged.put("sentToVendorAt", day + "T17:00:00");
        send(RETURNS, "RETURNS", day, damaged).andExpect(status().isOk());

        reconciliation(day)
                .andExpect(jsonPath("$.status", is("OK")))
                .andExpect(jsonPath("$.components.confirmed", is(5)))
                .andExpect(jsonPath("$.components.customerCancelled", is(1)))
                .andExpect(jsonPath("$.components.returnsReceived", is(1)))
                .andExpect(jsonPath("$.components.badReturnsSent", is(1)));
    }

    @Test
    void aLaterFileMovesAnOrderForwardButCannotRewriteIt() throws Exception {
        LocalDate day = LocalDate.now().minusDays(17);
        send(ORDERS, "ORDERS", day, order("MOVE-1", day, 4, 3)).andExpect(status().isOk());
        assertEquals("PARTIALLY_CONFIRMED", orderField("MOVE-1", "status"));

        Map<String, Object> shipped = order("MOVE-1", day, 4, 3);
        shipped.put("qtyShipped", 3);
        shipped.put("shippedAt", day.plusDays(1) + " 10:00");
        send(ORDERS, "ORDERS", day.plusDays(1), shipped).andExpect(status().isOk())
                .andExpect(jsonPath("$.created", is(0))).andExpect(jsonPath("$.updated", is(1)));
        assertEquals("SHIPPED", orderField("MOVE-1", "status"));

        // An old file would un-ship it, a changed one would rewrite the confirmed count: both refused, nothing changes.
        send(ORDERS, "ORDERS", day.plusDays(2), order("MOVE-1", day, 4, 3)).andExpect(status().isConflict());
        Map<String, Object> rewritten = new HashMap<>(shipped);
        rewritten.put("qtyConfirmed", 4);
        send(ORDERS, "ORDERS", day.plusDays(2), rewritten).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("MOVE-1")));
        assertEquals("3", orderField("MOVE-1", "qty_confirmed"));
        assertEquals("3", orderField("MOVE-1", "qty_shipped"));

        // The very same file again.
        send(ORDERS, "ORDERS", day.plusDays(1), shipped).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error", containsString("already imported")));

        // A return follows the same rule: it can be moved to stock later, not change its size.
        send(RETURNS, "RETURNS", day, returned("MOVE-R1", day, "03")).andExpect(status().isOk());
        Map<String, Object> moved = returned("MOVE-R1", day, "03");
        moved.put("movedToBalAt", day.plusDays(1) + " 09:00");
        send(RETURNS, "RETURNS", day.plusDays(1), moved).andExpect(status().isOk()).andExpect(jsonPath("$.updated", is(1)));
        moved.put("qty", 2);
        send(RETURNS, "RETURNS", day.plusDays(2), moved).andExpect(status().isConflict());
    }

    @Test
    void oneBadLineRefusesTheWholeFileAndNamesTheLine() throws Exception {
        LocalDate day = LocalDate.now().minusDays(20);
        Map<String, Object> good = order("BAD-GOOD", day, 1, 1);

        Map<String, Object> unknownSku = order("BAD-1", day, 1, 1);
        unknownSku.put("sku", "NOPE-1");
        refuse(ORDERS, "ORDERS", day, "NOPE-1", good, unknownSku);
        refuse(ORDERS, "ORDERS", day, "qty_confirmed", good, order("BAD-2", day, 1, 2));
        Map<String, Object> noTime = order("BAD-3", day, 1, 1);
        noTime.remove("confirmedAt");
        refuse(ORDERS, "ORDERS", day, "confirmed_at", good, noTime);
        Map<String, Object> tomorrow = order("BAD-4", day, 1, 1);
        tomorrow.put("confirmedAt", day.plusDays(1) + " 09:00");
        refuse(ORDERS, "ORDERS", day, "confirmed_at", good, tomorrow);
        Map<String, Object> excelDate = order("BAD-5", day, 1, 1);
        excelDate.put("createdAt", "12/12/2026 9:10");
        refuse(ORDERS, "ORDERS", day, "created_at", good, excelDate);
        Map<String, Object> reason = order("BAD-6", day, 1, 1);
        reason.put("qtyCancelled", 1);
        reason.put("cancelReason", "BORED");
        reason.put("cancelledAt", day + " 12:00");
        refuse(ORDERS, "ORDERS", day, "cancel_reason", good, reason);
        Map<String, Object> overShipped = order("BAD-7", day, 2, 1);
        overShipped.put("qtyShipped", 2);
        overShipped.put("shippedAt", day + " 13:00");
        refuse(ORDERS, "ORDERS", day, "qty_shipped", good, overShipped);
        refuse(ORDERS, "ORDERS", day, "twice", good, good);
        assertEquals(0, jdbc.queryForObject("select count(*) from order_lines where order_id like 'BAD-%'", Integer.class));

        Map<String, Object> goodToVendor = returned("BAD-R1", day, "03");
        goodToVendor.put("sentToVendorAt", day + " 12:00");
        refuse(RETURNS, "RETURNS", day, "sent_to_vendor_at", goodToVendor);
        refuse(RETURNS, "RETURNS", day, "return_code", returned("BAD-R2", day, "05"));

        // An order file sent as a return file, and someone who may not import.
        send(RETURNS, "ORDERS", day, returned("BAD-R3", day, "03")).andExpect(status().isBadRequest());
        sendAs(token("store_manager", "manager123"), ORDERS, "ORDERS", day, good).andExpect(status().isForbidden());
    }

    @Test
    void anOrderTheStoreCouldNotFindIsAFulfillmentIssueNotACancel() throws Exception {
        LocalDate day = LocalDate.now().minusDays(22);
        Map<String, Object> notFound = order("LOST-1", day, 2, 0);
        notFound.put("cancelReason", "NOT_FOUND");
        notFound.put("cancelledAt", day + " 11:00");
        send(ORDERS, "ORDERS", day, notFound).andExpect(status().isOk());
        mockMvc.perform(get("/api/fulfillment-issues").param("storeId", "2").param("from", day.toString()).param("to", day.toString())
                        .header("Authorization", "Bearer " + token("admin", "admin123")))
                .andExpect(jsonPath("$[?(@.issueType == 'NOT_FOUND' && @.count == 1)]").isNotEmpty());
    }

    @Test
    void aStockFileSaysWhichProductsHaveATotalThatDoesNotAddUp() throws Exception {
        LocalDate day = LocalDate.now().minusDays(24);
        // aud is everything in the store: bal + rac. The cable says 9, but 8 + 2 is 10.
        json(token("admin", "admin123"), "/api/admin/inventory-imports/synthetic", Map.of("storeId", 2, "asOf", day.toString(),
                "snapshotType", "SOD", "fileName", fileName(day, "SOD"), "rows",
                List.of(Map.of("sku", "SKU-1001", "bal", 5, "aud", 6, "rac", 1, "held", 0),
                        Map.of("sku", "SKU-2002", "bal", 8, "aud", 9, "rac", 2, "held", 0))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.audMismatchCount", is(1)))
                .andExpect(jsonPath("$.audMismatchSkus[0]", is("SKU-2002")));
    }

    private Map<String, Object> order(String id, LocalDate day, int ordered, int confirmed) {
        Map<String, Object> row = new HashMap<>(Map.of("orderId", id, "lineNo", 1, "sku", "sku-1001", "qtyOrdered", ordered,
                "qtyConfirmed", confirmed, "qtyCancelled", 0, "qtyShipped", 0, "createdAt", day + " 09:00"));
        if (confirmed > 0) {
            row.put("confirmedAt", day + " 09:10");
        }
        return row;
    }

    private Map<String, Object> returned(String id, LocalDate day, String code) {
        return new HashMap<>(Map.of("returnId", id, "lineNo", 1, "sku", "SKU-1001", "qty", 1, "returnCode", code, "receivedAt", day + " 10:00"));
    }

    @SafeVarargs
    private void refuse(String path, String type, LocalDate day, String mentions, Map<String, Object>... rows) throws Exception {
        send(path, type, day, rows).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString(mentions)));
    }

    @SafeVarargs
    private ResultActions send(String path, String type, LocalDate day, Map<String, Object>... rows) throws Exception {
        return sendAs(token("admin", "admin123"), path, type, day, rows);
    }

    @SafeVarargs
    private ResultActions sendAs(String token, String path, String type, LocalDate day, Map<String, Object>... rows) throws Exception {
        return json(token, path, Map.of("storeId", 2, "asOf", day.toString(), "fileName", fileName(day, type), "rows", List.of(rows)));
    }

    private void snapshot(LocalDate day, String type, int mouse) throws Exception {
        json(token("admin", "admin123"), "/api/admin/inventory-imports/synthetic", Map.of("storeId", 2, "asOf", day.toString(),
                "snapshotType", type, "fileName", fileName(day, type), "rows",
                List.of(Map.of("sku", "SKU-1001", "bal", mouse, "aud", mouse, "rac", 0, "held", 0),
                        Map.of("sku", "SKU-2002", "bal", 8, "aud", 8, "rac", 0, "held", 0)))).andExpect(status().isOk());
    }

    private ResultActions reconciliation(LocalDate day) throws Exception {
        return mockMvc.perform(get("/api/stores/2/reconciliation").param("date", day.toString())
                .header("Authorization", "Bearer " + token("admin", "admin123"))).andExpect(status().isOk());
    }

    private String fileName(LocalDate day, String type) {
        return "NORTH_" + day.toString().replace("-", "") + "_" + type + ".csv";
    }

    private ResultActions json(String token, String path, Object body) throws Exception {
        return mockMvc.perform(post(path).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)));
    }

    private String orderField(String orderId, String column) {
        return jdbc.queryForObject("select cast(" + column + " as varchar) from order_lines where order_id = ?", String.class, orderId);
    }

    private String token(String username, String password) throws Exception {
        return objectMapper.readTree(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asText();
    }
}
