package ua.obs.cards.domain.card;

public record WalletToken(WalletEnrollment enrollment, String reference, String state) { }
