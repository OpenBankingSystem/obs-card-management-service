package ua.obs.cards.web;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.vault.VaultRetentionService;
import ua.obs.cards.web.security.WorkloadIdentity;

@RestController
@RequestMapping("/internal/v1/clients/{clientId}/vault-retention")
public class VaultRetentionController {
    private final VaultRetentionService retention;
    public VaultRetentionController(VaultRetentionService retention) { this.retention = retention; }

    @PostMapping("/review")
    public VaultRetentionService.Report review(@AuthenticationPrincipal WorkloadIdentity identity,
            @PathVariable UUID clientId, @RequestParam(required = false) UUID after) {
        return retention.review(clientId, after, identity.workload());
    }

    @PostMapping("/{token}/erase")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void erase(@AuthenticationPrincipal WorkloadIdentity identity, @PathVariable UUID clientId,
            @PathVariable UUID token, @RequestBody VaultRetentionService.Approval approval) {
        retention.erase(clientId, token, approval, identity.workload());
    }
}
