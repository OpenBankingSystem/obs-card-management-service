package ua.obs.cards.domain.card;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

public record CardSnapshot(UUID id, UUID clientId, UUID holderId, UUID accountId, String providerCode,
        String bankAccountId, String currency, String productCode, CardForm form, String holderName,
        String bankCardId, String maskedPan, YearMonth expiry, UUID vaultToken, CardState state,
        CardControls controls, List<CardLimit> limits, List<WalletToken> wallets, UUID pendingCommand,
        long revision, Instant createdAt, Instant updatedAt) {
    public CardSnapshot { limits = List.copyOf(limits); wallets = List.copyOf(wallets); }
}
