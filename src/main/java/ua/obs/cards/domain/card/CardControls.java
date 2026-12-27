package ua.obs.cards.domain.card;

public record CardControls(boolean onlinePayments, boolean mailPhoneOrders, boolean verificationRequired) {
    public static CardControls secureDefaults() { return new CardControls(false, false, true); }
}
