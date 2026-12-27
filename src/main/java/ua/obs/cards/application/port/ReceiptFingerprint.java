package ua.obs.cards.application.port;

public interface ReceiptFingerprint {
    String fingerprint(String serializedReceipt);
    boolean matches(String serializedReceipt, String stored);
}
