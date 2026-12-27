package ua.obs.cards.web;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.vault.*;
import ua.obs.cards.web.security.WorkloadIdentity;

@RestController
@RequestMapping("/internal/v1/clients/{clientId}/stored-cards")
public class WorkloadVaultController {
    private final VaultService vault;
    public WorkloadVaultController(VaultService vault) { this.vault = vault; }
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_TOKENIZED",operation="CREATE",resourceType="CARD_VAULT_ENTRY")
    public SafeStoredCard enroll(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
                                  @RequestBody StoredCardRequest request) {
        return vault.enroll(clientId, request.holderId(), request.pan(), request.expiry(), request.purpose(), identity.workload());
    }
    @GetMapping
    public List<SafeStoredCard> browse(@PathVariable UUID clientId, @RequestParam UUID holderId,
            @RequestParam(defaultValue = "50") int pageSize, @RequestParam(defaultValue = "0") int page) {
        return vault.browse(clientId, holderId, pageSize, page);
    }
    @GetMapping("/{token}")
    public SafeStoredCard inspect(@PathVariable UUID clientId, @PathVariable UUID token) { return vault.inspect(clientId, token); }
    @DeleteMapping("/{token}")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_REVOKED",operation="CANCEL",resourceType="CARD_VAULT_ENTRY",resourceIndex=2)
    public SafeStoredCard revoke(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId, @PathVariable UUID token) {
        return vault.revoke(clientId, token, identity.workload());
    }
    @PostMapping("/{token}/confirm")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_CONFIRMED",operation="UPDATE",resourceType="CARD_VAULT_ENTRY",resourceIndex=2)
    public SafeStoredCard confirm(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId, @PathVariable UUID token) {
        return vault.confirm(clientId, token, identity.workload());
    }
    @PostMapping("/{token}/rotate")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_ROTATED",operation="UPDATE",resourceType="CARD_VAULT_ENTRY",resourceIndex=2)
    public SafeStoredCard rotate(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId, @PathVariable UUID token) {
        return vault.rotate(clientId, token, identity.workload());
    }
}
