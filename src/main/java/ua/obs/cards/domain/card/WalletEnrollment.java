package ua.obs.cards.domain.card;

import ua.obs.cards.domain.CardProblem;

public record WalletEnrollment(String walletProvider, String deviceReference) {
    public WalletEnrollment {
        if (walletProvider == null || !walletProvider.matches("[A-Z0-9_-]{1,32}")
                || deviceReference == null || !deviceReference.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new CardProblem(400, "INVALID_WALLET_ENROLLMENT");
    }
    public String key() { return walletProvider + ":" + deviceReference; }
}
