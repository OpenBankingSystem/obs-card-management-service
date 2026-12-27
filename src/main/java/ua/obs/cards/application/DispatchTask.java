package ua.obs.cards.application;
import java.util.UUID;
import ua.obs.cards.application.bank.BankInstruction;
public record DispatchTask(UUID leaseId, BankInstruction instruction, boolean inquiry) { }
