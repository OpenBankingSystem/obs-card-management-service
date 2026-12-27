package ua.obs.cards.domain.vault;

import java.time.YearMonth;
import ua.obs.cards.domain.CardProblem;

public final class CardDetails {
    private CardDetails() {
    }

    public static void validate(String pan, YearMonth expiry, CardPurpose purpose, YearMonth currentMonth) {
        if (pan == null || pan.length() < 12 || pan.length() > 19) {
            throw new CardProblem(400, "INVALID_CARD_NUMBER");
        }
        int checksum = 0;
        boolean doubleDigit = false;
        for (int position = pan.length() - 1; position >= 0; position--) {
            char character = pan.charAt(position);
            if (character < '0' || character > '9') {
                throw new CardProblem(400, "INVALID_CARD_NUMBER");
            }
            int digit = character - '0';
            if (doubleDigit) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            checksum += digit;
            doubleDigit = !doubleDigit;
        }
        if (checksum % 10 != 0 || pan.chars().allMatch(character -> character == '0')) {
            throw new CardProblem(400, "INVALID_CARD_NUMBER");
        }
        if (expiry == null || expiry.getYear() < 2000 || expiry.getYear() > 9999) {
            throw new CardProblem(400, "INVALID_CARD_EXPIRY");
        }
        if (purpose == null) {
            throw new CardProblem(400, "INVALID_CARD_PURPOSE");
        }
        if (purpose.requiresCurrentExpiry() && expiry.isBefore(currentMonth)) {
            throw new CardProblem(400, "EXPIRED_DEBIT_CARD");
        }
    }

    public static String mask(String pan) {
        return "************" + pan.substring(pan.length() - 4);
    }
}
