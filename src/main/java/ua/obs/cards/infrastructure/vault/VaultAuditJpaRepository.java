package ua.obs.cards.infrastructure.vault;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface VaultAuditJpaRepository extends JpaRepository<VaultAuditEntity, UUID> {
}
