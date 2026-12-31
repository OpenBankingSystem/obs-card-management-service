package ua.obs.cards.application.vault;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.cards.audit.AuditAttempt;
import ua.obs.cards.audit.ServiceAudit;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.VaultAudit;
import ua.obs.cards.domain.vault.VaultAuditAction;
import ua.obs.cards.domain.vault.VaultAuditEvent;
import ua.obs.cards.domain.vault.VaultRepository;

@Service
public class VaultRetentionService {
    private static final int PAGE_SIZE = 100;
    public record Report(UUID reportId, Instant asOf, UUID policyId, boolean erasureEnabled,
                         List<VaultRetentionPolicy.Item> items, long dueOnPage, UUID nextAfter) {}
    public record Approval(UUID policyId, Long expectedVersion) {}

    private final VaultRetentionStore store;
    private final VaultRepository vault;
    private final VaultRetentionPolicy policy;
    private final VaultAudit local;
    private final ServiceAudit audit;
    private final Clock clock;

    public VaultRetentionService(VaultRetentionStore store, VaultRepository vault, VaultRetentionPolicy policy,
                                 VaultAudit local, ServiceAudit audit, Clock clock) {
        this.store = store;
        this.vault = vault;
        this.policy = policy;
        this.local = local;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    @AuditAttempt(action="CARD_VAULT_RETENTION_REVIEWED", operation="CREATE", resourceType="CARD_VAULT_RETENTION_REPORT",
            clientIndex=0, callerIndex=2)
    public Report review(UUID clientId, UUID after, String actor) {
        Instant now = clock.instant();
        List<VaultRetentionStore.Entry> rows = store.review(clientId, YearMonth.from(now.atZone(ZoneOffset.UTC)),
                after, PAGE_SIZE + 1);
        List<VaultRetentionPolicy.Item> items = rows.stream().limit(PAGE_SIZE).map(row -> policy.assess(row, now)).toList();
        long due = items.stream().filter(VaultRetentionPolicy.Item::due).count();
        UUID id = UUID.randomUUID();
        audit.success(audit.caller(actor, clientId), "CARD_VAULT_RETENTION_REVIEWED", "CREATE",
                "CARD_VAULT_RETENTION_REPORT", id, null);
        return new Report(id, now, policy.policyId(), policy.erasureEnabled(), items, due,
                rows.size() > PAGE_SIZE ? items.getLast().token() : null);
    }

    @Transactional
    @AuditAttempt(action="CARD_VAULT_ERASED", operation="DELETE", resourceType="CARD_VAULT_ENTRY",
            clientIndex=0, resourceIndex=1, callerIndex=3)
    public void erase(UUID clientId, UUID token, Approval approval, String actor) {
        if (!policy.erasureEnabled()) throw new CardProblem(403, "VAULT_ERASURE_DISABLED");
        if (approval == null || approval.policyId() == null || approval.expectedVersion() == null || approval.expectedVersion() < 0)
            throw new CardProblem(400, "INVALID_ERASURE_APPROVAL");
        if (!policy.policyId().equals(approval.policyId())) throw new CardProblem(409, "VAULT_POLICY_CHANGED");
        // Same lock order as renewal. Recheck eligibility at execution time, never trust report fields from callers.
        UUID holderId = vault.holderOf(clientId, token).orElseThrow(() -> new CardProblem(404, "STORED_CARD_NOT_FOUND"));
        vault.lockOwner(clientId, holderId);
        VaultRetentionStore.Entry entry = store.lock(clientId, token)
                .orElseThrow(() -> new CardProblem(404, "STORED_CARD_NOT_FOUND"));
        if (entry.erasedAt() != null) return;
        if (entry.version() != approval.expectedVersion()) throw new CardProblem(409, "VAULT_REVIEW_STALE");
        Instant now = clock.instant();
        VaultRetentionPolicy.Item item = policy.assess(entry, now);
        if (!item.due()) throw new CardProblem(409, "VAULT_RETENTION_NOT_DUE");
        store.erase(clientId, entry, policy.policyId(), item.reason(), now);
        local.append(new VaultAuditEvent(UUID.randomUUID(), clientId, holderId, token, VaultAuditAction.ERASED,
                now, entry.keyId(), null, actor, null));
        audit.success(audit.caller(actor, clientId), "CARD_VAULT_ERASED", "DELETE", "CARD_VAULT_ENTRY",
                token, entry.version() + 1);
    }
}
