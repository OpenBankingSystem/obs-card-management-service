package ua.obs.cards.web;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.vault.ResolvedCard;
import ua.obs.cards.application.vault.VaultService;
import ua.obs.cards.web.security.WorkloadIdentity;

@RestController
public class TokenResolverController {
    private final VaultService vault;
    public TokenResolverController(VaultService vault) { this.vault = vault; }
    @PostMapping("/vault/v1/clients/{clientId}/tokens/{token}/resolve")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_RESOLVED",operation="UPDATE",resourceType="CARD_VAULT_ENTRY",resourceIndex=2)
    public ResolvedCard resolve(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId, @PathVariable UUID token) {
        return vault.resolve(clientId, token, identity.workload());
    }
}
