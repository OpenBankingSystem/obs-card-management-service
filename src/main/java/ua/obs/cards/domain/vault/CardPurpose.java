package ua.obs.cards.domain.vault;

public enum CardPurpose {
    DEBIT,
    CREDIT,
    BOTH;

    public boolean requiresCurrentExpiry() {
        return this == DEBIT || this == BOTH;
    }
}
