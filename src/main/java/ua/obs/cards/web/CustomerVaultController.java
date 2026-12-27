package ua.obs.cards.web;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.CardAccess;
import ua.obs.cards.application.vault.SafeStoredCard;
import ua.obs.cards.application.vault.VaultService;
import ua.obs.cards.web.security.CurrentUser;

@RestController
@RequestMapping("/api/v1/stored-cards")
public class CustomerVaultController {
    private final VaultService vault;
    private final CardAccess access;
    public CustomerVaultController(VaultService vault, CardAccess access) { this.vault = vault; this.access = access; }
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_TOKENIZED",operation="CREATE",resourceType="CARD_VAULT_ENTRY")
    public SafeStoredCard enroll(@CurrentUser AccessIdentity identity, @RequestBody StoredCardRequest request) {
        access.require(identity, "TOKENIZE", "CARDS", identity.clientId().toString());
        return vault.enroll(identity.clientId(), request.holderId(), request.pan(), request.expiry(), request.purpose(), actor(identity));
    }
    @GetMapping
    public List<SafeStoredCard> browse(@CurrentUser AccessIdentity identity, @RequestParam UUID holderId,
            @RequestParam(defaultValue = "50") int pageSize, @RequestParam(defaultValue = "0") int page) {
        access.require(identity, "READ", "CARDS", identity.clientId().toString());
        return vault.browse(identity.clientId(), holderId, pageSize, page).stream()
                .filter(card -> access.allowed(identity, "READ", "STORED_CARD", card.token().toString())).toList();
    }
    @GetMapping("/{token}")
    public SafeStoredCard inspect(@CurrentUser AccessIdentity identity, @PathVariable UUID token) {
        access.require(identity, "READ", "STORED_CARD", token.toString());
        return vault.inspect(identity.clientId(), token);
    }
    @DeleteMapping("/{token}")
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_REVOKED",operation="CANCEL",resourceType="CARD_VAULT_ENTRY",resourceIndex=1)
    public SafeStoredCard revoke(@CurrentUser AccessIdentity identity, @PathVariable UUID token) {
        access.require(identity, "MANAGE", "STORED_CARD", token.toString());
        return vault.revoke(identity.clientId(), token, actor(identity));
    }
    private static String actor(AccessIdentity identity) { return "user:" + identity.userId(); }
}
