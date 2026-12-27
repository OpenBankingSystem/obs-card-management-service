package ua.obs.cards.application.bank;

import java.time.YearMonth;

public record BankCardData(
        String bankCardId,
        String state,
        String pan,
        String maskedPan,
        YearMonth expiry) {
    @Override
    public String toString() {
        return "BankCardData[REDACTED]";
    }
}
