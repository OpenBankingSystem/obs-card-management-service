package ua.obs.cards.web;

import java.time.YearMonth;
import java.util.UUID;
import ua.obs.cards.domain.vault.CardPurpose;

public record StoredCardRequest(UUID holderId, String pan, YearMonth expiry, CardPurpose purpose) {
    @Override public String toString() { return "StoredCardRequest[data=REDACTED]"; }
}
