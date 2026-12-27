package ua.obs.cards.application.bank;

import java.util.UUID;

public record BankReceipt(
        UUID commandId,
        String requestId,
        String outcome,
        String rejectionCode,
        BankCardData card,
        String walletReference) {
    @Override
    public String toString() {
        return "BankReceipt[commandId=" + commandId + ", cardPresent=" + (card != null) + "]";
    }
}
