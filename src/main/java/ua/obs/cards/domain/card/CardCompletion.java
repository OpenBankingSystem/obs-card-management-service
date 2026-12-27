package ua.obs.cards.domain.card;

import java.time.YearMonth;
import java.util.UUID;

public record CardCompletion(String bankCardId, CardState state, String maskedPan, YearMonth expiry,
                             UUID vaultToken, String walletReference) { }
