package ua.obs.cards.application.bank;

import java.util.UUID;

public interface BankGateway {
    BankReceipt submit(BankInstruction instruction);

    BankReceipt inquire(String providerCode, UUID commandId);
}
