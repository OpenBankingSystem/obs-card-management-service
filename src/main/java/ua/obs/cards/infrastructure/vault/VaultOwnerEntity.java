package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "vault_owner_lock", schema = "cards")
public class VaultOwnerEntity {
    @EmbeddedId
    private VaultOwnerId id;

    protected VaultOwnerEntity() {
    }
}
