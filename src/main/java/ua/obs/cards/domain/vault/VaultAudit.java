package ua.obs.cards.domain.vault;

public interface VaultAudit {
    void append(VaultAuditEvent event);
}
