package com.example.springbootpostgresapi;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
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

/** Admins manage every account. Store managers add and remove plain staff in their own store, and nothing more. */
@SpringBootTest
@AutoConfigureMockMvc
class UserManagementTest {

    private static final String PASSWORD = "first-pass-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void adminCreatesAUserWithARoleWhoCanThenSignIn() throws Exception {
        create(admin(), "New.Reviewer", "ROLE_REVIEWER", 2L).andExpect(status().isCreated())
                .andExpect(jsonPath("$.username", is("new.reviewer")))
                .andExpect(jsonPath("$.role", is("ROLE_REVIEWER")))
                .andExpect(jsonPath("$.storeId", is(2)))
                .andExpect(jsonPath("$.password").doesNotExist());
        JsonNode session = firstLogin("new.reviewer");
        assertEquals("ROLE_REVIEWER", session.get("role").asText());
        call(get("/api/products/low-stock").param("storeId", "2"), session.get("accessToken").asText()).andExpect(status().isOk());
        call(get("/api/products/low-stock").param("storeId", "1"), session.get("accessToken").asText()).andExpect(status().isForbidden());

        create(admin(), "new.reviewer", "ROLE_USER", 1L).andExpect(status().isConflict());
        create(admin(), "no.store", "ROLE_USER", null).andExpect(status().isBadRequest());
        create(admin(), "bad.store", "ROLE_USER", 999L).andExpect(status().isBadRequest());
        create(admin(), "bad.role", "ROLE_OWNER", 1L).andExpect(status().isBadRequest());
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_events where action_type = 'USER_CREATED' and details like '%new.reviewer%' and actor_username = 'admin'", Integer.class));
    }

    @Test
    void adminGivesASelfRegisteredUserAStoreAndARoleAtOnce() throws Exception {
        String token = json(mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("username", "walk.in", "email", "walk.in@example.com", "password", PASSWORD))))
                .andExpect(status().isCreated())).get("accessToken").asText();
        call(get("/api/dashboard/summary"), token).andExpect(status().isForbidden());

        long id = idOf("walk.in");
        update(admin(), id, "ROLE_STORE_MANAGER", 3L).andExpect(status().isOk()).andExpect(jsonPath("$.storeId", is(3)));
        // The token they already hold follows the new role and store.
        call(get("/api/dashboard/summary"), token).andExpect(status().isOk());
        call(get("/api/users"), token).andExpect(status().isOk());
        update(admin(), id, "ROLE_USER", 3L).andExpect(status().isOk());
        call(get("/api/users"), token).andExpect(status().isForbidden());
        update(admin(), id, "ROLE_USER", null).andExpect(status().isBadRequest());
    }

    @Test
    void aDeletedUserLosesAccessAtOnceAndTheNameStaysReserved() throws Exception {
        long id = json(create(admin(), "leaver", "ROLE_USER", 1L).andExpect(status().isCreated())).get("id").asLong();
        JsonNode session = firstLogin("leaver");

        call(delete("/api/users/" + id), admin()).andExpect(status().isNoContent());

        call(get("/api/products"), session.get("accessToken").asText()).andExpect(status().isUnauthorized());
        mockMvc.perform(body(post("/api/auth/refresh"), Map.of("refreshToken", session.get("refreshToken").asText()))).andExpect(status().isUnauthorized());
        mockMvc.perform(body(post("/api/auth/login"), Map.of("username", "leaver", "password", "own-pass-123"))).andExpect(status().isUnauthorized());
        call(get("/api/users"), admin()).andExpect(jsonPath("$[*].username", not(hasItem("leaver"))));
        update(admin(), id, "ROLE_ADMIN", 1L).andExpect(status().isNotFound());
        call(delete("/api/users/" + id), admin()).andExpect(status().isNotFound());

        // History names people by username, so nobody else may become "leaver". Personal data is gone.
        create(admin(), "leaver", "ROLE_USER", 1L).andExpect(status().isConflict());
        Map<String, Object> row = jdbc.queryForMap("select email, password from app_users where id = ?", id);
        assertFalse(row.get("EMAIL").toString().contains("leaver"));
        assertFalse(row.get("PASSWORD").toString().startsWith("$2"));
        // The email is free again, for example for the same person under a new name.
        call(body(post("/api/users"), Map.of("username", "leaver2", "email", "leaver@example.com", "password", PASSWORD, "role", "ROLE_USER", "storeId", 1)), admin())
                .andExpect(status().isCreated());
    }

    @Test
    void nobodyCanLockThemselvesOutOrRemoveTheLastAdmin() throws Exception {
        long adminId = idOf("admin");
        call(delete("/api/users/" + adminId), admin()).andExpect(status().isConflict());
        update(admin(), adminId, "ROLE_USER", 1L).andExpect(status().isConflict());

        // A second admin is removed by the first; the first is then the last one.
        long secondId = json(create(admin(), "second.admin", "ROLE_ADMIN", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeId", nullValue()))).get("id").asLong();
        call(delete("/api/users/" + secondId), admin()).andExpect(status().isNoContent());
        login("admin", "admin123");
    }

    @Test
    void aStoreManagerManagesOnlyStaffOfTheirOwnStore() throws Exception {
        String manager = login("store_manager", "manager123").get("accessToken").asText(); // store 1
        // The store is theirs whether or not they say so.
        long staffId = json(create(manager, "floor.staff", "ROLE_USER", null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.storeId", is(1))).andExpect(jsonPath("$.role", is("ROLE_USER")))).get("id").asLong();

        // A manager who could make a reviewer could approve their own proposals.
        for (String role : new String[] {"ROLE_REVIEWER", "ROLE_STORE_MANAGER", "ROLE_ADMIN"}) {
            create(manager, "sneaky", role, 1L).andExpect(status().isForbidden());
        }
        create(manager, "sneaky", "ROLE_USER", 2L).andExpect(status().isForbidden());
        update(manager, staffId, "ROLE_REVIEWER", 1L).andExpect(status().isForbidden());

        long otherStore = json(create(admin(), "north.staff", "ROLE_USER", 2L).andExpect(status().isCreated())).get("id").asLong();
        call(get("/api/users"), manager).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].username", hasItem("floor.staff")))
                .andExpect(jsonPath("$[*].username", not(hasItem("north.staff"))))
                .andExpect(jsonPath("$[?(@.username == 'reviewer')].canManage", is(java.util.List.of(false))))
                .andExpect(jsonPath("$[?(@.username == 'floor.staff')].canManage", is(java.util.List.of(true))));
        call(delete("/api/users/" + otherStore), manager).andExpect(status().isNotFound());
        call(delete("/api/users/" + idOf("reviewer")), manager).andExpect(status().isForbidden());
        call(delete("/api/users/" + staffId), manager).andExpect(status().isNoContent());
    }

    @Test
    void aPasswordTheManagerMayKnowDoesNotSurviveAPromotion() throws Exception {
        String manager = login("store_manager", "manager123").get("accessToken").asText(); // store 1
        long id = json(create(manager, "rising.star", "ROLE_USER", null).andExpect(status().isCreated())).get("id").asLong();
        // The manager made this account, so they can also be the one who chose "its own" password.
        String token = firstLogin("rising.star").get("accessToken").asText();

        update(admin(), id, "ROLE_REVIEWER", 1L).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", org.hamcrest.Matchers.containsString("temporary password")));
        call(body(put("/api/users/" + id), Map.of("role", "ROLE_REVIEWER", "storeId", 1, "password", "short")), admin()).andExpect(status().isBadRequest());
        call(get("/api/products"), token).andExpect(status().isOk()); // refused changes change nothing
        call(body(put("/api/users/" + id), Map.of("role", "ROLE_REVIEWER", "storeId", 1, "password", "from-the-admin-1")), admin())
                .andExpect(status().isOk()).andExpect(jsonPath("$.role", is("ROLE_REVIEWER")));

        call(get("/api/products"), token).andExpect(status().isUnauthorized());
        mockMvc.perform(body(post("/api/auth/login"), Map.of("username", "rising.star", "password", "own-pass-123"))).andExpect(status().isUnauthorized());
        assertEquals(true, login("rising.star", "from-the-admin-1").get("mustChangePassword").asBoolean());
        // Any other change leaves the password alone.
        update(admin(), id, "ROLE_USER", 2L).andExpect(status().isOk());
        login("rising.star", "from-the-admin-1");
    }

    @Test
    void staffReviewersAndStrangersCannotManageUsers() throws Exception {
        for (String[] who : new String[][] {{"user", "user123"}, {"reviewer", "reviewer123"}}) {
            String token = login(who[0], who[1]).get("accessToken").asText();
            call(get("/api/users"), token).andExpect(status().isForbidden());
            create(token, "nope", "ROLE_USER", 1L).andExpect(status().isForbidden());
            call(delete("/api/users/" + idOf("store_manager")), token).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/users")).andExpect(status().isUnauthorized());
    }

    private ResultActions create(String token, String username, String role, Long storeId) throws Exception {
        Map<String, Object> user = new HashMap<>(Map.of("username", username, "email", username + "@example.com", "password", PASSWORD, "role", role));
        user.put("storeId", storeId);
        return call(body(post("/api/users"), user), token);
    }

    private ResultActions update(String token, long id, String role, Long storeId) throws Exception {
        Map<String, Object> change = new HashMap<>(Map.of("role", role));
        change.put("storeId", storeId);
        return call(body(put("/api/users/" + id), change), token);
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

    private String admin() throws Exception {
        return login("admin", "admin123").get("accessToken").asText();
    }

    private JsonNode login(String username, String password) throws Exception {
        return json(mockMvc.perform(body(post("/api/auth/login"), Map.of("username", username, "password", password))).andExpect(status().isOk()));
    }

    /** Signs in with the password the admin chose and replaces it, as the app requires. */
    private JsonNode firstLogin(String username) throws Exception {
        String token = login(username, PASSWORD).get("accessToken").asText();
        return json(call(body(put("/api/auth/password"), Map.of("currentPassword", PASSWORD, "newPassword", "own-pass-123")), token).andExpect(status().isOk()));
    }

    private long idOf(String username) {
        return jdbc.queryForObject("select id from app_users where username = ?", Long.class, username);
    }
}
