package com.example.springbootpostgresapi.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The single-product deals retailers run most:
 * BUY_X_GET_Y_FREE (buy 1 get 1 free, buy 2 get 1 free = "3 for 2", buy 3 get 2 free),
 * MULTIBUY_PRICE (2 for 15), BUY_X_GET_Y_PERCENT_OFF (buy 1 get 1 half price) and AMOUNT_OFF (1.50 off).
 * ponytail: basket deals (spend 50 save 10, mix and match across products, gift with purchase) need a checkout
 * engine that sees the whole basket; add them when there is one.
 */
public record PromotionDeal(String mechanic, int buyQty, int getQty, BigDecimal dealPrice, BigDecimal percentOff,
                            BigDecimal amountOff, LocalDate startDate, LocalDate endDate) {

    private static final int MAX_QTY = 20;
    private static final int MAX_DAYS = 90;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** Reads and checks the terms. Dates must make sense; prices are checked separately against the shelf price. */
    public static PromotionDeal parse(JsonNode v) {
        String mechanic = v.path("mechanic").asText("");
        LocalDate start = date(v, "startDate");
        LocalDate end = date(v, "endDate");
        if (end.isBefore(start)) {
            throw bad("endDate must not be before startDate");
        }
        if (start.plusDays(MAX_DAYS - 1).isBefore(end)) {
            throw bad("A promotion can run for at most " + MAX_DAYS + " days");
        }
        return switch (mechanic) {
            case "BUY_X_GET_Y_FREE" -> new PromotionDeal(mechanic, qty(v, "buyQty", 1), qty(v, "getQty", 1), null, null, null, start, end);
            case "MULTIBUY_PRICE" -> new PromotionDeal(mechanic, qty(v, "buyQty", 2), 0, money(v, "dealPrice"), null, null, start, end);
            case "BUY_X_GET_Y_PERCENT_OFF" -> {
                BigDecimal percent = money(v, "percentOff");
                if (percent.compareTo(BigDecimal.ONE) < 0 || percent.compareTo(BigDecimal.valueOf(99)) > 0) {
                    throw bad("percentOff must be between 1 and 99");
                }
                yield new PromotionDeal(mechanic, qty(v, "buyQty", 1), qty(v, "getQty", 1), null, percent, null, start, end);
            }
            case "AMOUNT_OFF" -> new PromotionDeal(mechanic, 1, 0, null, null, money(v, "amountOff"), start, end);
            default -> throw bad("mechanic must be BUY_X_GET_Y_FREE, MULTIBUY_PRICE, BUY_X_GET_Y_PERCENT_OFF or AMOUNT_OFF");
        };
    }

    /** Average price a shopper pays per unit when taking the deal in full, at the given shelf price, in cents. */
    public BigDecimal effectiveUnitPrice(BigDecimal shelfPrice) {
        return exactUnitPrice(shelfPrice).setScale(2, RoundingMode.HALF_UP);
    }

    // Unrounded, so the saving percent is not skewed by rounding the unit price first (0.85 BOGOF is 50%, not 49%).
    private BigDecimal exactUnitPrice(BigDecimal shelfPrice) {
        BigDecimal units = BigDecimal.valueOf(buyQty + getQty);
        BigDecimal value = switch (mechanic) {
            case "BUY_X_GET_Y_FREE" -> shelfPrice.multiply(BigDecimal.valueOf(buyQty)).divide(units, 4, RoundingMode.HALF_UP);
            case "MULTIBUY_PRICE" -> dealPrice.divide(BigDecimal.valueOf(buyQty), 4, RoundingMode.HALF_UP);
            case "BUY_X_GET_Y_PERCENT_OFF" -> shelfPrice.multiply(BigDecimal.valueOf(buyQty)
                            .add(BigDecimal.valueOf(getQty).multiply(HUNDRED.subtract(percentOff)).divide(HUNDRED, 4, RoundingMode.HALF_UP)))
                    .divide(units, 4, RoundingMode.HALF_UP);
            default -> shelfPrice.subtract(amountOff);
        };
        return value;
    }

    /** Whole-percent saving against the shelf price. */
    public int savingPercent(BigDecimal shelfPrice) {
        return HUNDRED.subtract(exactUnitPrice(shelfPrice).multiply(HUNDRED).divide(shelfPrice, 0, RoundingMode.HALF_UP)).intValue();
    }

    /** A deal that saves nothing, or gives the product away, is refused. */
    public void requireRealSaving(BigDecimal shelfPrice, HttpStatus status) {
        BigDecimal unit = exactUnitPrice(shelfPrice);
        if (unit.signum() <= 0) {
            throw new ResponseStatusException(status, "Promotion would give the product away");
        }
        if (unit.compareTo(shelfPrice) >= 0) {
            throw new ResponseStatusException(status, "Promotion saves nothing at the current price of " + shelfPrice);
        }
    }

    /** What shoppers read: "Buy 1 get 1 free", "2 for 15", "Buy 1 get 1 half price", "1.50 off". */
    public String label() {
        return switch (mechanic) {
            // "Buy 2 get 1 free" is known as "3 for 2" (and buy 3 get 1 free as "4 for 3").
            case "BUY_X_GET_Y_FREE" -> getQty == 1 && buyQty >= 2 ? (buyQty + 1) + " for " + buyQty : "Buy " + buyQty + " get " + getQty + " free";
            case "MULTIBUY_PRICE" -> buyQty + " for " + plain(dealPrice);
            case "BUY_X_GET_Y_PERCENT_OFF" -> "Buy " + buyQty + " get " + getQty
                    + (percentOff.compareTo(BigDecimal.valueOf(50)) == 0 ? " half price" : " at " + plain(percentOff) + "% off");
            default -> plain(amountOff) + " off";
        };
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static int qty(JsonNode v, String field, int min) {
        JsonNode node = v.get(field);
        if (node == null || !node.canConvertToInt() || node.asInt() < min || node.asInt() > MAX_QTY || !node.isIntegralNumber()) {
            throw bad(field + " must be a whole number from " + min + " to " + MAX_QTY);
        }
        return node.asInt();
    }

    private static BigDecimal money(JsonNode v, String field) {
        JsonNode node = v.get(field);
        if (node == null || !node.isNumber() || node.decimalValue().signum() <= 0) {
            throw bad(field + " must be a number above 0");
        }
        return node.decimalValue().setScale(2, RoundingMode.HALF_UP);
    }

    private static LocalDate date(JsonNode v, String field) {
        try {
            return LocalDate.parse(v.path(field).asText(""));
        } catch (DateTimeParseException e) {
            throw bad(field + " must be a date as yyyy-MM-dd");
        }
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
