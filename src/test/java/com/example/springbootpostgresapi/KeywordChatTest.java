package com.example.springbootpostgresapi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** Without Claude, the chat must pick the right lookup and say what it found, or say that it did not understand. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:keywordchat;MODE=PostgreSQL;DB_CLOSE_DELAY=-1") // the seed only: exact figures
@DirtiesContext
class KeywordChatTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void aDateIsNotAProductNumber() throws Exception {
        // Seed day 5 November: mouse 2 short, cable 1 short.
        for (String question : new String[] {"Why does stock not match on 5 November 2026, and which product is it?", "variance on Nov 5th, 2026?",
                "Show reconciliation for 2026-11-05"}) {
            JsonNode reply = ask(question);
            assertEquals("getDailyReconciliation", tool(reply), question);
            assertEquals("2026-11-05", reply.at("/toolCalls/0/args/date").asText(), question);
            says(reply, "2026-11-05", "3 units short", "Wireless Mouse (SKU-1001) -2", "USB-C Cable (SKU-2002) -1");
        }
        JsonNode impossible = ask("reconciliation for 31 November");
        assertEquals("", tool(impossible));
        says(impossible, "31 November", "not a real date");
    }

    @Test
    void lowStockNamesTheProducts() throws Exception {
        for (String question : new String[] {"Which products are running low?", "Which products are low on stock?", "What is out of stock?", "low stock"}) {
            JsonNode reply = ask(question);
            assertEquals("getLowStockProducts", tool(reply), question);
            says(reply, "USB-C Cable (SKU-2002)", "6 left", "STALE");
        }
        says(ask("low stock", 3), "No stock data"); // an empty list there means unknown, not fine
    }

    @Test
    void aProductIsFoundByItsSkuOrId() throws Exception {
        for (String question : new String[] {"How much SKU-2002 do we have?", "how many of sku-2002", "tell me about product 2"}) {
            JsonNode reply = ask(question);
            assertEquals("getProductDetails", tool(reply), question);
            says(reply, "USB-C Cable (SKU-2002)", "6 available", "1 in checkouts", "STALE");
        }
        JsonNode unknown = ask("How much SKU-9999 do we have?");
        assertEquals("", tool(unknown));
        says(unknown, "SKU-9999");
        says(ask("how much SKU-2002", 3), "No stock data");
    }

    @Test
    void otherAnswersStateWhatWasFound() throws Exception {
        says(ask("discount suggestions"), "SKU-2002", "10%");
        says(ask("Give me the dashboard summary"), "low-stock", "STALE");
        says(ask("dashboard summary", 3), "No stock data");
        says(ask("Any fulfillment issues?"), "1 good return", "waiting");
        says(ask("fulfillment issues on 2026-11-05"), "1 order line", "could not find");
        says(ask("Any fulfillment issues?", 3), "No fulfillment issues");
    }

    @Test
    void whatIsNotUnderstoodIsNeverAnsweredWithData() throws Exception {
        for (String question : new String[] {"Which products arrived 3 days ago?", "I bought 12 products in 2025", "hello", "What is our refund policy?"}) {
            JsonNode reply = ask(question);
            assertEquals("", tool(reply), question);
            says(reply, "I can answer");
        }
    }

    private JsonNode ask(String question) throws Exception {
        return ask(question, 1);
    }

    private JsonNode ask(String question, int store) throws Exception {
        String token = objectMapper.readTree(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"admin\",\"password\":\"admin123\"}")).andReturn().getResponse().getContentAsString()).get("accessToken").asText();
        JsonNode reply = objectMapper.readTree(mockMvc.perform(post("/api/chat").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(Map.of("message", question, "storeId", store)))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(reply.get("answer").asText().contains("matches the request"));
        return reply;
    }

    private static String tool(JsonNode reply) {
        return reply.at("/toolCalls/0/toolName").asText();
    }

    private static void says(JsonNode reply, String... parts) {
        String answer = reply.get("answer").asText();
        for (String part : parts) {
            assertTrue(answer.contains(part), "Expected \"" + part + "\" in: " + answer);
        }
    }
}
