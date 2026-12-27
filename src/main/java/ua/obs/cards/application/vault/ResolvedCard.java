package ua.obs.cards.application.vault;

import java.time.YearMonth;

public record ResolvedCard(String pan, YearMonth expiry) {
    @Override
    public String toString() {
        return "ResolvedCard[data=REDACTED]";
    }
}
