package com.example.springbootpostgresapi;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.springbootpostgresapi.ai.orchestration.ClaudeChatService;
import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Signing up creates an organization with its first store. Organizations never see or touch each other's data. */
@SpringBootTest
@AutoConfigureMockMvc
class OrganizationTest {

    private static final String PASSWORD = "own-pass-123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ClaudeChatService claudeChatService;

    @Test
    void signingUpCreatesAnOrganizationItsStoreAndItsAdmin() throws Exception {
        JsonNode session = json(signUp("corner.owner", "Corner Shops", "main", "Corner Shop").andExpect(status().isCreated())
                .andExpect(jsonPath("$.role", is("ROLE_ADMIN"))).andExpect(jsonPath("$.mustChangePassword", is(false))));
        String token = session.get("accessToken").asText();
        // MAIN is also a store of the demo organization: codes only have to be unique within one.
        call(get("/api/stores"), token).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id", is(session.get("storeId").asInt())))
                .andExpect(jsonPath("$[0].storeCode", is("MAIN"))).andExpect(jsonPath("$[0].name", is("Corner Shop")))
                .andExpect(jsonPath("$[0].organizationName", is("Corner Shops")));
        call(get("/api/dashboard/summary"), token).andExpect(status().isOk()).andExpect(jsonPath("$.status", is("NO_DATA")));
        call(get("/api/products"), token).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        call(get("/api/audit/events"), token).andExpect(jsonPath("$[*].actorUsername", everyItem(is("corner.owner"))))
                .andExpect(jsonPath("$[*].actionType", hasItem("ORGANIZATION_CREATED")));
    }

    @Test
    void aRefusedSignUpLeavesNothingBehind() throws Exception {
        signUp("bad.code", "Refused Ltd", "MA IN", "Shop").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.storeCode").exists());
        signUp("bad.name", "Refused Ltd", "MAIN", " ").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.storeName").exists());
        signUp("bad.org", "x".repeat(101), "MAIN", "Shop").andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.organizationName").exists());
        signUp("admin", "Refused Ltd", "MAIN", "Shop").andExpect(status().isBadRequest());
        assertEquals(0, jdbc.queryForObject("select count(*) from organizations where name = 'Refused Ltd'", Integer.class));
    }

    @Test
    void anotherOrganizationsDataCannotBeSeenOrChanged() throws Exception {
        String theirs = login("admin", "admin123"); // organization 1, stores 1 to 3
        JsonNode me = json(signUp("rival.owner", "Rival", "RIVAL", "Rival One").andExpect(status().isCreated()));
        String mine = me.get("accessToken").asText();
        long myStore = me.get("storeId").asLong();
        long theirProduct = jdbc.queryForObject("select id from products where sku = 'SKU-1001' and organization_id = 1", Long.class);
        long theirProposal = json(call(body(post("/api/proposals"), discount("SKU-3003", 1L)), login("store_manager", "manager123")).andExpect(status().isCreated())).get("id").asLong();
        long theirUser = jdbc.queryForObject("select id from app_users where username = 'reviewer'", Long.class);

        // By store id: the same answer as for a store that does not exist.
        for (String path : List.of("/api/dashboard/summary?storeId=1", "/api/products/low-stock?storeId=1", "/api/fulfillment-issues?storeId=1",
                "/api/promotions?storeId=1", "/api/proposals/suggestions?storeId=1", "/api/stores/1/reconciliation",
                "/api/stores/1/reconciliation/range?from=2026-11-04&to=2026-11-05", "/api/products/" + theirProduct + "/details?storeId=1")) {
            call(get(path), mine).andExpect(status().isNotFound());
        }
        call(body(post("/api/chat"), Map.of("message", "low stock", "storeId", 1)), mine).andExpect(status().isNotFound());
        call(body(post("/api/mcp?storeId=1"), Map.of("jsonrpc", "2.0", "id", 1, "method", "tools/list")), mine).andExpect(status().isNotFound());

        // By product id, also through my own store and through the assistant's tools.
        call(get("/api/products/" + theirProduct), mine).andExpect(status().isNotFound());
        call(get("/api/products/" + theirProduct + "/details").param("storeId", String.valueOf(myStore)), mine).andExpect(status().isNotFound());
        call(body(put("/api/products/" + theirProduct), product("SKU-1001", "Mine now", 29.99)), mine).andExpect(status().isNotFound());
        call(delete("/api/products/" + theirProduct), mine).andExpect(status().isNotFound());
        assertTrue(claudeChatService.runTool("getProductDetails", Map.of("productId", String.valueOf(theirProduct)), myStore).error());

        // Proposals and imports.
        call(get("/api/proposals"), mine).andExpect(jsonPath("$", hasSize(0)));
        call(get("/api/proposals/pending"), mine).andExpect(jsonPath("$", hasSize(0)));
        call(body(post("/api/proposals/" + theirProposal + "/review"), Map.of("decision", "APPROVE")), mine).andExpect(status().isNotFound());
        call(post("/api/proposals/" + theirProposal + "/apply"), mine).andExpect(status().isNotFound());
        call(body(post("/api/proposals"), discount("SKU-1001", myStore)), mine).andExpect(status().isBadRequest());
        call(body(post("/api/proposals"), discount("SKU-1001", 1L)), mine).andExpect(status().isNotFound());
        importStock(mine, 1, "MAIN", "SKU-1001").andExpect(status().isNotFound());
        for (String kind : List.of("order", "return")) {
            Map<String, Object> row = kind.equals("order")
                    ? Map.of("orderId", "X-1", "lineNo", 1, "sku", "SKU-1001", "qtyOrdered", 1, "qtyConfirmed", 0, "qtyCancelled", 0, "qtyShipped", 0, "createdAt", LocalDate.now() + " 00:00")
                    : Map.of("returnId", "X-1", "lineNo", 1, "sku", "SKU-1001", "qty", 1, "returnCode", "03", "receivedAt", LocalDate.now() + " 00:00");
            call(body(post("/api/admin/" + kind + "-imports"), Map.of("storeId", 1, "asOf", LocalDate.now().toString(),
                    "fileName", "MAIN_" + LocalDate.now().toString().replace("-", "") + "_" + kind.toUpperCase() + "S.csv", "rows", List.of(row))), mine).andExpect(status().isNotFound());
        }

        // Users: not listed, not changed, and nobody can be placed in someone else's store.
        call(get("/api/users"), mine).andExpect(jsonPath("$[*].username", is(List.of("rival.owner"))));
        call(body(put("/api/users/" + theirUser), Map.of("role", "ROLE_ADMIN", "storeId", myStore, "password", PASSWORD)), mine).andExpect(status().isNotFound());
        call(body(put("/api/users/" + theirUser + "/password"), Map.of("password", PASSWORD)), mine).andExpect(status().isNotFound());
        call(delete("/api/users/" + theirUser), mine).andExpect(status().isNotFound());
        call(body(post("/api/users"), Map.of("username", "planted", "email", "planted@example.com", "password", PASSWORD, "role", "ROLE_USER", "storeId", 1)), mine)
                .andExpect(status().isBadRequest());

        // And the other way round: the demo admin sees nothing of mine.
        call(body(post("/api/products"), product("RIVAL-1", "Secret", 5)), mine).andExpect(status().isCreated());
        call(get("/api/products"), theirs).andExpect(jsonPath("$[*].sku", not(hasItem("RIVAL-1"))));
        call(get("/api/users"), theirs).andExpect(jsonPath("$[*].username", not(hasItem("rival.owner"))));
        call(get("/api/audit/events"), theirs).andExpect(jsonPath("$[*].actorUsername", not(hasItem("rival.owner"))));
        call(get("/api/stores"), theirs).andExpect(jsonPath("$[*].storeCode", is(List.of("MAIN", "NORTH", "SOUTH"))));
        call(get("/api/dashboard/summary").param("storeId", String.valueOf(myStore)), theirs).andExpect(status().isNotFound());
    }

    @Test
    void theSameSkuBelongsToEachOrganizationSeparately() throws Exception {
        JsonNode me = json(signUp("twin.owner", "Twin", "TWIN", "Twin One").andExpect(status().isCreated()));
        String mine = me.get("accessToken").asText();
        long store = me.get("storeId").asLong();
        long id = json(call(body(post("/api/products"), product("SKU-1001", "Other mouse", 10)), mine).andExpect(status().isCreated())).get("id").asLong();
        call(body(post("/api/products"), product("sku-1001", "Twice", 10)), mine).andExpect(status().isBadRequest());

        // One product here, so one row is full coverage; the demo products are neither needed nor zeroed.
        importStock(mine, store, "TWIN", "SKU-1001").andExpect(status().isOk()).andExpect(jsonPath("$.missingSkuCount", is(0)));
        call(get("/api/products/" + id + "/details").param("storeId", String.valueOf(store)), mine).andExpect(jsonPath("$.available", is(7)));
        call(get("/api/admin/inventory-imports"), mine).andExpect(jsonPath("$", hasSize(1)));
        call(get("/api/admin/inventory-imports"), login("admin", "admin123")).andExpect(jsonPath("$[*].storeCode", not(hasItem("TWIN"))));

        // A price change reaches my product only. A second person has to approve it.
        double before = jdbc.queryForObject("select price from products where sku = 'SKU-1001' and organization_id = 1", Double.class);
        long proposal = json(call(body(post("/api/proposals"), discount("SKU-1001", store)), mine).andExpect(status().isCreated())).get("id").asLong();
        call(body(post("/api/users"), Map.of("username", "twin.reviewer", "email", "tr@example.com", "password", "first-pass-1", "role", "ROLE_REVIEWER", "storeId", store)), mine)
                .andExpect(status().isCreated());
        String setup = json(signIn("twin.reviewer", "first-pass-1")).get("accessToken").asText();
        String reviewer = json(call(body(put("/api/auth/password"), Map.of("currentPassword", "first-pass-1", "newPassword", PASSWORD)), setup)).get("accessToken").asText();
        call(body(post("/api/proposals/" + proposal + "/review"), Map.of("decision", "APPROVE")), reviewer).andExpect(status().isOk());
        call(post("/api/proposals/" + proposal + "/apply"), mine).andExpect(status().isOk());
        assertEquals(9.0, jdbc.queryForObject("select price from products where id = ?", Double.class, id));
        assertEquals(before, jdbc.queryForObject("select price from products where sku = 'SKU-1001' and organization_id = 1", Double.class));
    }

    @Test
    void everyOrganizationKeepsItsOwnLastAdmin() throws Exception {
        String mine = json(signUp("lonely.owner", "Lonely", "ONE", "One").andExpect(status().isCreated())).get("accessToken").asText();
        long secondId = json(call(body(post("/api/users"), Map.of("username", "lonely.two", "email", "two@example.com", "password", "first-pass-1", "role", "ROLE_ADMIN")), mine)
                .andExpect(status().isCreated())).get("id").asLong();
        String setup = json(signIn("lonely.two", "first-pass-1")).get("accessToken").asText();
        String second = json(call(body(put("/api/auth/password"), Map.of("currentPassword", "first-pass-1", "newPassword", PASSWORD)), setup)).get("accessToken").asText();
        // An admin without a store of their own still sees only their organization.
        call(get("/api/stores"), second).andExpect(jsonPath("$[*].storeCode", is(List.of("ONE"))));
        call(get("/api/products"), second).andExpect(jsonPath("$", hasSize(0)));
        long firstId = jdbc.queryForObject("select id from app_users where username = 'lonely.owner'", Long.class);
        call(delete("/api/users/" + firstId), second).andExpect(status().isNoContent());
        call(delete("/api/users/" + secondId), second).andExpect(status().isConflict());
    }

    @Test
    void anAdminAddsStoresToTheirOwnOrganizationOnly() throws Exception {
        JsonNode me = json(signUp("chain.owner", "Chain", "ONE", "Branch one").andExpect(status().isCreated()));
        String mine = me.get("accessToken").asText();
        long id = json(call(body(post("/api/stores"), Map.of("storeCode", "north", "name", " Branch two ", "organizationId", 1)), mine).andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeCode", is("NORTH"))).andExpect(jsonPath("$.name", is("Branch two"))).andExpect(jsonPath("$.organizationName", is("Chain")))).get("id").asLong();
        // Usable at once: in the list, on the dashboard, for uploads and for new accounts.
        call(get("/api/stores"), mine).andExpect(jsonPath("$[*].storeCode", is(List.of("ONE", "NORTH"))));
        call(get("/api/dashboard/summary").param("storeId", String.valueOf(id)), mine).andExpect(status().isOk());
        call(body(post("/api/products"), product("CHAIN-1", "Thing", 5)), mine).andExpect(status().isCreated());
        importStock(mine, id, "NORTH", "CHAIN-1").andExpect(status().isOk());
        call(body(post("/api/users"), Map.of("username", "chain.staff", "email", "cs@example.com", "password", PASSWORD, "role", "ROLE_USER", "storeId", id)), mine).andExpect(status().isCreated());
        call(get("/api/audit/events"), mine).andExpect(jsonPath("$[*].actionType", hasItem("STORE_CREATED")));

        call(body(post("/api/stores"), Map.of("storeCode", "North", "name", "Again")), mine).andExpect(status().isConflict());
        call(body(post("/api/stores"), Map.of("storeCode", "NO_RTH", "name", "Bad code")), mine).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.storeCode").exists());
        call(body(post("/api/stores"), Map.of("storeCode", "EAST", "name", " ")), mine).andExpect(status().isBadRequest()).andExpect(jsonPath("$.fields.name").exists());
        call(get("/api/stores"), login("admin", "admin123")).andExpect(jsonPath("$[*].storeCode", is(List.of("MAIN", "NORTH", "SOUTH"))));
        for (String[] who : new String[][] {{"store_manager", "manager123"}, {"reviewer", "reviewer123"}, {"user", "user123"}}) {
            call(body(post("/api/stores"), Map.of("storeCode", "SNEAKY", "name", "Sneaky")), login(who[0], who[1])).andExpect(status().isForbidden());
        }
        mockMvc.perform(body(post("/api/stores"), Map.of("storeCode", "SNEAKY", "name", "Sneaky"))).andExpect(status().isUnauthorized());
    }

    @Test
    void aToolCallWithoutAStoreIsRefusedInsteadOfUsingStoreOne() {
        assertFalse(claudeChatService.runTool("getLowStockProducts", Map.of(), 1L).error());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> tools.executeTool("getLowStockProducts", Map.of()));
    }

    @Autowired
    private com.example.springbootpostgresapi.ai.tools.RetailMindToolService tools;

    private ResultActions signUp(String username, String organization, String storeCode, String storeName) throws Exception {
        return mockMvc.perform(body(post("/api/auth/register"), Map.of("username", username, "email", username + "@example.com", "password", PASSWORD,
                "organizationName", organization, "storeCode", storeCode, "storeName", storeName)));
    }

    private ResultActions importStock(String token, long store, String code, String sku) throws Exception {
        return call(body(post("/api/admin/inventory-imports/synthetic"), Map.of("storeId", store, "snapshotType", "SOD", "asOf", LocalDate.now().toString(),
                "fileName", code + "_" + LocalDate.now().toString().replace("-", "") + "_SOD.csv",
                "rows", List.of(Map.of("sku", sku, "bal", 8, "aud", 8, "rac", 0, "held", 1)))), token);
    }

    private static Map<String, Object> product(String sku, String name, double price) {
        return Map.of("sku", sku, "name", name, "price", price, "stock", 0);
    }

    private static Map<String, Object> discount(String sku, Long store) {
        return new HashMap<>(Map.of("proposalType", "DISCOUNT", "targetSku", sku, "storeId", store, "proposedValues", "{\"discountPercent\":10}"));
    }

    private ResultActions signIn(String username, String password) throws Exception {
        return mockMvc.perform(body(post("/api/auth/login"), Map.of("username", username, "password", password))).andExpect(status().isOk());
    }

    private String login(String username, String password) throws Exception {
        return json(signIn(username, password)).get("accessToken").asText();
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String token) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Object body) throws Exception {
        return request.contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body));
    }

    private JsonNode json(ResultActions result) throws Exception {
        return objectMapper.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
