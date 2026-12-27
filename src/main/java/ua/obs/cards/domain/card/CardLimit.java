package ua.obs.cards.domain.card;

import java.util.Currency;
import java.util.Set;
import ua.obs.cards.domain.CardProblem;

public record CardLimit(String category, String period, String currency, long amountMinor, Integer transactionCount) {
    public CardLimit {
        if (!Set.of("TOTAL", "CASH_ATM", "POS", "ONLINE", "OTHER").contains(category == null ? "" : category)
                || !Set.of("INSTANT", "DAY", "WEEK", "MONTH", "QUARTER", "YEAR").contains(period == null ? "" : period)
                || currency == null || !currency.matches("[A-Z]{3}") || amountMinor < 0
                || transactionCount != null && transactionCount < 0) throw new CardProblem(400, "INVALID_CARD_LIMIT");
        try { Currency.getInstance(currency); }
        catch (IllegalArgumentException exception) { throw new CardProblem(400, "INVALID_CURRENCY"); }
    }
    public String key() { return category + ":" + period + ":" + currency; }
}
