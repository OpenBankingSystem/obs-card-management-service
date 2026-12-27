package ua.obs.cards.web;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import ua.obs.cards.domain.card.*;

public record CardView(UUID id, UUID holderId, UUID accountId, String providerCode, String productCode, CardForm form,
        String holderName, String maskedPan, YearMonth expiry, UUID storedCardToken, CardState state,
        CardControls controls, List<CardLimit> limits, List<WalletToken> wallets, UUID pendingCommand,
        long revision, Instant createdAt, Instant updatedAt) {
    public static CardView from(CardSnapshot value) {
        return new CardView(value.id(), value.holderId(), value.accountId(), value.providerCode(), value.productCode(), value.form(),
                value.holderName(), value.maskedPan(), value.expiry(), value.vaultToken(), value.state(), value.controls(), value.limits(),
                value.wallets(), value.pendingCommand(), value.revision(), value.createdAt(), value.updatedAt());
    }
}
