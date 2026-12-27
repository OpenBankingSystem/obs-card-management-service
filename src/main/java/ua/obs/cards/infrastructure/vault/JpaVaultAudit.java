package ua.obs.cards.infrastructure.vault;

import org.springframework.stereotype.Repository;
import ua.obs.cards.domain.vault.VaultAudit;
import ua.obs.cards.domain.vault.VaultAuditEvent;

@Repository
public class JpaVaultAudit implements VaultAudit {
    private final VaultAuditJpaRepository repository;

    public JpaVaultAudit(VaultAuditJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public void append(VaultAuditEvent event) {
        repository.save(VaultAuditEntity.from(event));
    }
}
