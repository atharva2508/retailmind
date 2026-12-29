package com.example.springbootpostgresapi.ai.orchestration;

import com.example.springbootpostgresapi.ai.tools.RetailMindToolService;
import com.example.springbootpostgresapi.service.InventoryService;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Claude answers when an API key is set. Without one, or when the call fails, the keyword rules below pick one lookup
 * and state its figures. The web page shows only the answer text, so the text must carry them. A question that fits no
 * rule gets the help line: a wrong lookup is worse than none.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RetailMindChatService {

    private static final int MAX_NAMED = 5;
    private static final String HELP = "I can answer questions about low stock, one product by its SKU (for example \"how many SKU-2002\"), "
            + "reconciliation for a day (\"why does stock not match on 21 December\"), fulfillment issues, discount suggestions, or a store summary.";

    private static final Pattern RECONCILIATION = Pattern.compile("recon|varian|mismatch|(not|n't) (match|add up)|(stock|units?) missing|missing (stock|units?)");
    private static final Pattern LOW_STOCK = Pattern.compile("\\b(low|risk)\\b.*\\bstock\\b|\\bstock\\b.*\\b(low|risk)\\b|at risk|(run|running|ran) (low|out)|out of stock|reorder");
    private static final Pattern FULFILLMENT = Pattern.compile("fulfil|\\bissues?\\b");
    private static final Pattern DISCOUNT = Pattern.compile("discount|promo|price cut");
    private static final Pattern SUMMARY = Pattern.compile("summary|dashboard|overview|executive");
    // Only a number right after "product": any other number may be a date or a quantity.
    private static final Pattern PRODUCT_ID = Pattern.compile("\\bproduct (?:id |number |no\\.? )?#?(\\d+)\\b");
    private static final Pattern SKU = Pattern.compile("\\b(?=[a-z0-9-]*[a-z])(?=[a-z0-9-]*\\d)[a-z0-9]+(?:-[a-z0-9]+)+\\b");

    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");
    private static final String MONTH = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*";
    private static final Pattern ISO_DATE = Pattern.compile("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b");
    private static final Pattern DAY_MONTH = Pattern.compile("\\b(\\d{1,2})(?:st|nd|rd|th)? (?:of )?" + MONTH + "(?:,? (\\d{4}))?\\b");
    private static final Pattern MONTH_DAY = Pattern.compile("\\b" + MONTH + " (\\d{1,2})(?:st|nd|rd|th)?(?:,? (\\d{4}))?\\b");

    private final RetailMindToolService toolService;
    private final ClaudeChatService claudeChatService;
    private final InventoryService inventoryService;

    private record Reply(String answer, String tool, Map<String, String> args, List<Map<String, Object>> data) {}

    public Map<String, Object> answer(String message, Long storeId, String conversationId) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Message is required");
        }

        if (claudeChatService.isEnabled()) {
            try {
                return claudeChatService.answer(message, storeId, conversationId);
            } catch (RuntimeException e) {
                log.warn("Claude call failed, answering with keyword routing: {}", e.toString());
            }
        }

        Reply reply = route(message.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "), storeId);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("requestId", UUID.randomUUID().toString());
        response.put("conversationId", conversationId != null ? conversationId : "default");
        response.put("engine", "keyword");
        response.put("toolCalls", reply.tool() == null ? List.of() : List.of(Map.of("toolName", reply.tool(), "args", reply.args())));
        response.put("answer", reply.answer());
        response.put("data", reply.data());
        return response;
    }

    private Reply route(String text, Long storeId) {
        boolean reconciliation = RECONCILIATION.matcher(text).find();
        boolean fulfillment = FULFILLMENT.matcher(text).find();
        if (reconciliation || fulfillment) {
            Optional<LocalDate> day;
            try {
                day = date(text);
            } catch (DateTimeException e) {
                return say(e.getMessage());
            }
            return reconciliation ? reconciliation(storeId, day) : fulfillment(storeId, day);
        }
        if (DISCOUNT.matcher(text).find()) {
            return discounts(storeId);
        }
        Matcher id = PRODUCT_ID.matcher(text);
        if (id.find()) {
            return product(storeId, Long.parseLong(id.group(1)));
        }
        String unknownSku = null;
        Matcher sku = SKU.matcher(text);
        while (sku.find()) {
            String code = sku.group().toUpperCase(Locale.ROOT);
            Optional<Long> productId = inventoryService.findProductId(storeId, code);
            if (productId.isPresent()) {
                return product(storeId, productId.get());
            }
            unknownSku = code;
        }
        if (LOW_STOCK.matcher(text).find()) {
            return lowStock(storeId);
        }
        if (SUMMARY.matcher(text).find()) {
            return summary(storeId);
        }
        return say(unknownSku != null ? "There is no product with SKU " + unknownSku + ". " + HELP : HELP);
    }

    private static Reply say(String answer) {
        return new Reply(answer, null, Map.of(), List.of());
    }

    private Reply run(String tool, Long storeId, Map<String, String> extra, Function<List<Map<String, Object>>, String> toText) {
        Map<String, String> args = new LinkedHashMap<>(extra);
        args.put("storeId", String.valueOf(storeId));
        List<Map<String, Object>> data = toolService.executeTool(tool, args);
        return new Reply(toText.apply(data), tool, args, data);
    }

    private Reply reconciliation(Long storeId, Optional<LocalDate> day) {
        LocalDate asked = day.orElse(LocalDate.now());
        Reply reply = run("getDailyReconciliation", storeId, Map.of("date", asked.toString()), data -> reconciliationText(data.get(0)));
        // The day is usually not closed yet: without a date in the question, yesterday is the useful answer.
        if (day.isEmpty() && "NO_DATA".equals(reply.data().get(0).get("status"))) {
            Reply yesterday = run("getDailyReconciliation", storeId, Map.of("date", asked.minusDays(1).toString()), data -> reconciliationText(data.get(0)));
            if (!"NO_DATA".equals(yesterday.data().get(0).get("status"))) {
                return yesterday;
            }
        }
        return reply;
    }

    @SuppressWarnings("unchecked")
    private static String reconciliationText(Map<String, Object> day) {
        Object date = day.get("businessDate");
        if ("NO_DATA".equals(day.get("status"))) {
            return "No snapshot data for " + date + ", so reconciliation is not possible for that day.";
        }
        if ("OK".equals(day.get("status"))) {
            return "Stock matches on " + date + ": " + day.get("expectedEodBal") + " units expected at the end of the day, and that is what was counted.";
        }
        int bal = (Integer) day.get("balVariance");
        int rac = (Integer) day.get("racVariance");
        StringBuilder text = new StringBuilder("On " + date + " ")
                .append(bal == 0 ? "stock matches" : "stock is " + difference(bal) + " (" + day.get("expectedEodBal") + " expected, " + ((Integer) day.get("expectedEodBal") + bal) + " counted)")
                .append(rac == 0 ? "." : (bal == 0 ? ", but" : ", and") + " returns waiting in the store are " + difference(rac) + ".");
        List<Map<String, Object>> products = (List<Map<String, Object>>) day.get("products");
        text.append(named(" Products off balance: ", products.stream().filter(p -> p.get("missing") == null).toList(), p -> {
            int stock = (Integer) p.get("balVariance");
            int returns = (Integer) p.get("racVariance");
            return name(p) + (stock != 0 ? " " + signed(stock) : "") + (returns != 0 ? " (returns " + signed(returns) + ")" : "");
        }));
        text.append(named(" Counted at only one end of the day: ", products.stream().filter(p -> p.get("missing") != null).toList(), RetailMindChatService::name));
        return text.append(" The numbers show what is off, not why; the Reconciliation screen has the full calculation.").toString();
    }

    private Reply lowStock(Long storeId) {
        return run("getLowStockProducts", storeId, Map.of(), items -> {
            String status = inventoryService.storeDataStatus(storeId);
            if ("NO_DATA".equals(status)) {
                return noStockData();
            }
            if (items.isEmpty()) {
                return "No product is at or below its reorder level." + ("STALE".equals(status) ? " But the stock data is STALE: the latest count is older than yesterday." : "");
            }
            List<Map<String, Object>> lowestFirst = items.stream().sorted(java.util.Comparator.comparingInt(i -> (Integer) i.get("available"))).toList();
            return count(items.size(), "product") + " at or below the reorder level: "
                    + named("", lowestFirst, i -> name(i) + ", " + i.get("available") + " left" + ("STALE".equals(i.get("dataStatus")) ? " (STALE, counted " + day(i.get("asOf")) + ")" : ""));
        });
    }

    private Reply product(Long storeId, Long productId) {
        return run("getProductDetails", storeId, Map.of("productId", productId.toString()), data -> {
            Map<String, Object> p = data.get(0);
            if (p.get("available") == null) {
                return "No stock data for " + name(p) + " in this store yet.";
            }
            return name(p) + ": " + p.get("available") + " available, " + p.get("inCheckout") + " in checkouts, " + p.get("hold") + " confirmed and waiting to ship, "
                    + p.get("goodReturn") + " good returns waiting to go back to stock, " + p.get("unavailable") + " bad returns. "
                    + ("STALE".equals(p.get("dataStatus")) ? "This is STALE: counted " : "Counted ") + day(p.get("asOf")) + ".";
        });
    }

    private Reply discounts(Long storeId) {
        return run("getDiscountSuggestions", storeId, Map.of(), items -> items.isEmpty()
                ? "No discount suggestions for this store right now."
                : "Suggested for a 10% discount because stock is low or at risk: " + named("", items, i -> String.valueOf(i.get("targetSku")))
                        + " These are only suggestions; a change starts under Pricing proposals.");
    }

    private Reply fulfillment(Long storeId, Optional<LocalDate> day) {
        LocalDate from = day.orElse(LocalDate.now().minusDays(7));
        LocalDate to = day.orElse(LocalDate.now());
        String period = day.isPresent() ? "on " + from : "in the last 7 days";
        return run("getFulfillmentIssues", storeId, Map.of("from", from.toString(), "to", to.toString()), issues -> issues.isEmpty()
                ? "No fulfillment issues " + period + "."
                : issues.stream().map(i -> "NOT_FOUND".equals(i.get("issueType"))
                        ? count((Integer) i.get("count"), "order line") + " " + period + " that the store could not find."
                        // Not limited to the period: these are all still waiting today.
                        : count((Integer) i.get("count"), "good return") + " waiting more than 2 days to go back to stock.").collect(Collectors.joining(" ")));
    }

    private Reply summary(Long storeId) {
        return run("getDashboardSummary", storeId, Map.of(), data -> {
            Map<String, Object> s = data.get(0);
            boolean noData = "NO_DATA".equals(s.get("dataStatus"));
            return (noData ? noStockData() + " " : count((Integer) s.get("lowStockCount"), "low-stock product") + ", ")
                    + count((Integer) s.get("fulfillmentIssuesCount"), "kind") + " of fulfillment issue and "
                    + count((Integer) s.get("pendingProposalCount"), "pricing proposal") + " waiting for review."
                    + ("STALE".equals(s.get("dataStatus")) ? " The stock data is STALE: the latest count is older than yesterday." : "");
        });
    }

    /** The day a question names. No year means the latest such day that is not in the future. */
    private static Optional<LocalDate> date(String text) {
        LocalDate today = LocalDate.now();
        Matcher iso = ISO_DATE.matcher(text);
        if (iso.find()) {
            return Optional.of(realDate(iso.group(), Integer.valueOf(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3))));
        }
        Matcher dayFirst = DAY_MONTH.matcher(text);
        if (dayFirst.find()) {
            return Optional.of(realDate(dayFirst.group(), year(dayFirst.group(3)), MONTHS.indexOf(dayFirst.group(2)) + 1, Integer.parseInt(dayFirst.group(1))));
        }
        Matcher monthFirst = MONTH_DAY.matcher(text);
        if (monthFirst.find()) {
            return Optional.of(realDate(monthFirst.group(), year(monthFirst.group(3)), MONTHS.indexOf(monthFirst.group(1)) + 1, Integer.parseInt(monthFirst.group(2))));
        }
        if (text.contains("yesterday")) {
            return Optional.of(today.minusDays(1));
        }
        return text.contains("today") ? Optional.of(today) : Optional.empty();
    }

    private static Integer year(String digits) {
        return digits == null ? null : Integer.valueOf(digits);
    }

    private static LocalDate realDate(String typed, Integer year, int month, int day) {
        try {
            if (year != null) {
                return LocalDate.of(year, month, day);
            }
            LocalDate thisYear = LocalDate.of(LocalDate.now().getYear(), month, day);
            return thisYear.isAfter(LocalDate.now()) ? thisYear.minusYears(1) : thisYear;
        } catch (DateTimeException e) {
            String shown = Pattern.compile("\\b[a-z]").matcher(typed).replaceAll(m -> m.group().toUpperCase(Locale.ROOT));
            throw new DateTimeException(shown + " is not a real date.");
        }
    }

    /** Lists the first few by name and counts the rest. Empty when there is nothing to list. */
    private static String named(String intro, List<Map<String, Object>> items, Function<Map<String, Object>, String> toText) {
        if (items.isEmpty()) {
            return "";
        }
        return intro + items.stream().limit(MAX_NAMED).map(toText).collect(Collectors.joining("; "))
                + (items.size() > MAX_NAMED ? "; and " + (items.size() - MAX_NAMED) + " more." : ".");
    }

    private static String name(Map<String, Object> product) {
        return product.get("name") + " (" + product.get("sku") + ")";
    }

    private static String noStockData() {
        return "No stock data for this store yet, so low stock is unknown.";
    }

    private static String day(Object asOf) {
        return String.valueOf(asOf).substring(0, 10);
    }

    private static String count(int number, String noun) {
        return number + " " + noun + (number == 1 ? "" : "s");
    }

    private static String signed(int number) {
        return number > 0 ? "+" + number : String.valueOf(number);
    }

    private static String difference(int variance) {
        return count(Math.abs(variance), "unit") + (variance < 0 ? " short" : " over");
    }
}
