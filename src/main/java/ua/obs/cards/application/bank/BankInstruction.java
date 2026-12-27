package ua.obs.cards.application.bank;

import java.util.List;
import java.util.UUID;
import ua.obs.cards.domain.card.CardControls;
import ua.obs.cards.domain.card.CardLimit;
import ua.obs.cards.domain.card.WalletEnrollment;

public record BankInstruction(
        UUID commandId,
        UUID cardId,
        UUID clientId,
        UUID holderId,
        UUID accountId,
        String providerCode,
        String bankAccountId,
        String productCode,
        String form,
        String holderName,
        String bankCardId,
        String action,
        String reason,
        CardControls controls,
        List<CardLimit> limits,
        WalletEnrollment wallet) {
    public BankInstruction {
        limits = limits == null ? List.of() : List.copyOf(limits);
    }

    @Override
    public String toString() {
        return "BankInstruction[commandId=" + commandId + ", cardId=" + cardId + "]";
    }
}
