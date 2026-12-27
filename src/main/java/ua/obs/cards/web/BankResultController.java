package ua.obs.cards.web;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.BankCommandLedger;
import ua.obs.cards.application.CommandView;
import ua.obs.cards.application.bank.BankReceipt;
import ua.obs.cards.web.security.WorkloadIdentity;

@RestController
public class BankResultController {
    private final BankCommandLedger ledger;
    public BankResultController(BankCommandLedger ledger) { this.ledger = ledger; }
    @PostMapping("/bank/v1/clients/{clientId}/commands/{id}/result")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_BANK_COMMAND_UPDATED",operation="UPDATE",resourceType="CARD_COMMAND",resourceIndex=2)
    public CommandView result(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
                              @PathVariable UUID id, @RequestBody BankReceipt receipt) {
        return ledger.callback(clientId, id, identity.workload(), receipt);
    }
}
