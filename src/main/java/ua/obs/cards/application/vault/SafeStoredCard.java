package ua.obs.cards.application.vault;

import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.CardState;
import ua.obs.cards.domain.vault.StoredCard;

public record SafeStoredCard(UUID token, UUID clientId, UUID holderId, String maskedPan,
        YearMonth expiry, CardPurpose purpose, CardState state, Instant createdAt) {
    public static SafeStoredCard from(StoredCard card) {
        return new SafeStoredCard(card.token(), card.clientId(), card.holderId(), card.maskedPan(),
                card.expiry(), card.purpose(), card.state(), card.createdAt());
    }
}
