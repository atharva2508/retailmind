package com.example.springbootpostgresapi;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Changing your own password, resetting someone else's, and the forced change after a temporary one. */
@SpringBootTest
@AutoConfigureMockMvc
class PasswordTest {

    private static final String TEMPORARY = "temporary-1";
    private static final String OWN = "my-own-pass-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aTemporaryPasswordOnlyLetsYouChooseYourOwn() throws Exception {
        create("temp.one", "ROLE_USER", 1);
        JsonNode first = signIn("temp.one", TEMPORARY);
        assertTrue(first.get("mustChangePassword").asBoolean());
        String token = first.get("accessToken").asText();

        for (String path : new String[] {"/api/products", "/api/dashboard/summary", "/api/proposals"}) {
            call(get(path), token).andExpect(status().isForbidden()).andExpect(jsonPath("$.error", containsString("new password")));
        }
        call(body(post("/api/chat"), Map.of("message", "low stock")), token).andExpect(status().isForbidden());
        // Refreshing does not get around it.
        JsonNode refreshed = json(mockMvc.perform(body(post("/api/auth/refresh"), Map.of("refreshToken", first.get("refreshToken").asText()))).andExpect(status().isOk()));
        assertTrue(refreshed.get("mustChangePassword").asBoolean());
        call(get("/api/products"), refreshed.get("accessToken").asText()).andExpect(status().isForbidden());

        // Keeping the temporary password is not choosing your own.
        change(token, TEMPORARY, TEMPORARY).andExpect(status().isBadRequest());
        JsonNode after = json(change(token, TEMPORARY, OWN).andExpect(status().isOk()));
        assertFalse(after.get("mustChangePassword").asBoolean());
        call(get("/api/products"), after.get("accessToken").asText()).andExpect(status().isOk());
        assertFalse(signIn("temp.one", OWN).get("mustChangePassword").asBoolean());
    }

    @Test
    void changingYourPasswordEndsEveryOtherSessionAtOnce() throws Exception {
        create("changer", "ROLE_USER", 1);
        String setup = signIn("changer", TEMPORARY).get("accessToken").asText();
        change(setup, TEMPORARY, OWN).andExpect(status().isOk());
        JsonNode laptop = signIn("changer", OWN);
        JsonNode phone = signIn("changer", OWN);

        change(laptop.get("accessToken").asText(), "not-my-password", "another-pass-1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error", containsString("current password")));
        change(laptop.get("accessToken").asText(), OWN, "short").andExpect(status().isBadRequest());
        JsonNode renewed = json(change(laptop.get("accessToken").asText(), OWN, "another-pass-1").andExpect(status().isOk()));

        call(get("/api/products"), renewed.get("accessToken").asText()).andExpect(status().isOk());
        call(get("/api/products"), phone.get("accessToken").asText()).andExpect(status().isUnauthorized());
        call(get("/api/products"), laptop.get("accessToken").asText()).andExpect(status().isUnauthorized());
        mockMvc.perform(body(post("/api/auth/refresh"), Map.of("refreshToken", phone.get("refreshToken").asText()))).andExpect(status().isUnauthorized());
        login("changer", OWN).andExpect(status().isUnauthorized());
        signIn("changer", "another-pass-1");
        assertEquals(2, jdbc.queryForObject("select count(*) from audit_events where action_type = 'PASSWORD_CHANGED' and actor_username = 'changer'", Integer.class));
        mockMvc.perform(body(put("/api/auth/password"), Map.of("currentPassword", OWN, "newPassword", "x-another-pass"))).andExpect(status().isUnauthorized());
    }

    @Test
    void guessingTheCurrentPasswordFromAStolenSessionIsLocked() throws Exception {
        create("guessed", "ROLE_USER", 1);
        String token = signIn("guessed", TEMPORARY).get("accessToken").asText();
        for (int i = 0; i < 5; i++) {
            change(token, "guess-number-" + i, OWN).andExpect(status().isBadRequest());
        }
        change(token, TEMPORARY, OWN).andExpect(status().isTooManyRequests());
    }

    @Test
    void anAdminResetGivesATemporaryPasswordAndUnlocksTheAccount() throws Exception {
        long id = create("forgetful", "ROLE_REVIEWER", 2);
        String old = json(change(signIn("forgetful", TEMPORARY).get("accessToken").asText(), TEMPORARY, OWN)).get("accessToken").asText();
        for (int i = 0; i < 5; i++) {
            login("forgetful", "what-was-it-" + i).andExpect(status().isUnauthorized());
        }
        login("forgetful", OWN).andExpect(status().isTooManyRequests());

        reset(admin(), id, "short").andExpect(status().isBadRequest());
        reset(admin(), id, "temporary-2").andExpect(status().isNoContent());

        call(get("/api/products"), old).andExpect(status().isUnauthorized());
        assertTrue(signIn("forgetful", "temporary-2").get("mustChangePassword").asBoolean());
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_events where action_type = 'PASSWORD_RESET' and actor_username = 'admin' and entity_id = ?", Integer.class, id));
        // Passwords never reach the audit trail.
        assertEquals(0, jdbc.queryForObject("select count(*) from audit_events where details like '%temporary-%' or details like '%" + OWN + "%'", Integer.class));
    }

    @Test
    void aManagerResetsOnlyTheirOwnStaff() throws Exception {
        String manager = signIn("store_manager", "manager123").get("accessToken").asText(); // store 1
        long staff = create("own.staff", "ROLE_USER", 1);
        long elsewhere = create("other.staff", "ROLE_USER", 2);
        reset(manager, staff, "temporary-2").andExpect(status().isNoContent());
        signIn("own.staff", "temporary-2");

        reset(manager, elsewhere, "temporary-2").andExpect(status().isNotFound());
        // With a reviewer's or admin's password a manager could approve their own proposals.
        for (String other : new String[] {"reviewer", "admin"}) {
            reset(manager, idOf(other), "temporary-2").andExpect(status().isForbidden());
        }
        // Your own password is changed with the current one, never reset.
        reset(manager, idOf("store_manager"), "temporary-2").andExpect(status().is4xxClientError());
        reset(admin(), idOf("admin"), "temporary-2").andExpect(status().isConflict());
        reset(signIn("user", "user123").get("accessToken").asText(), staff, "temporary-2").andExpect(status().isForbidden());
        signIn("admin", "admin123");
        signIn("reviewer", "reviewer123");
    }

    @Test
    void existingAndSelfRegisteredAccountsAreNotForcedToChange() throws Exception {
        assertFalse(signIn("user", "user123").get("mustChangePassword").asBoolean());
        mockMvc.perform(body(post("/api/auth/register"), Map.of("username", "chose.own", "email", "chose.own@example.com", "password", OWN)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.mustChangePassword", is(false)));
    }

    private long create(String username, String role, int storeId) throws Exception {
        return json(call(body(post("/api/users"), Map.of("username", username, "email", username + "@example.com", "password", TEMPORARY,
                "role", role, "storeId", storeId)), admin()).andExpect(status().isCreated())).get("id").asLong();
    }

    private ResultActions change(String token, String current, String next) throws Exception {
        return call(body(put("/api/auth/password"), Map.of("currentPassword", current, "newPassword", next)), token);
    }

    private ResultActions reset(String token, long id, String password) throws Exception {
        return call(body(put("/api/users/" + id + "/password"), Map.of("password", password)), token);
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
        return signIn("admin", "admin123").get("accessToken").asText();
    }

    private ResultActions login(String username, String password) throws Exception {
        return mockMvc.perform(body(post("/api/auth/login"), Map.of("username", username, "password", password)));
    }

    private JsonNode signIn(String username, String password) throws Exception {
        return json(login(username, password).andExpect(status().isOk()));
    }

    private long idOf(String username) {
        return jdbc.queryForObject("select id from app_users where username = ?", Long.class, username);
    }
}
