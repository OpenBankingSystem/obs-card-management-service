package ua.obs.cards.infrastructure.vault;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import ua.obs.cards.domain.vault.StoredCard;
import ua.obs.cards.domain.vault.VaultRepository;

@Repository
public class JpaVaultRepository implements VaultRepository {
    private final StoredCardJpaRepository cards;
    private final VaultOwnerJpaRepository owners;

    public JpaVaultRepository(StoredCardJpaRepository cards, VaultOwnerJpaRepository owners) {
        this.cards = cards;
        this.owners = owners;
    }

    @Override
    public void lockOwner(UUID clientId, UUID holderId) {
        owners.ensureOwner(clientId, holderId);
        owners.lock(new VaultOwnerId(clientId, holderId))
                .orElseThrow(() -> new IllegalStateException("Card holder lock is unavailable"));
    }

    @Override
    public Optional<StoredCard> findByFingerprint(UUID clientId, UUID holderId, String fingerprint) {
        return cards.findActiveByFingerprint(clientId, holderId, fingerprint)
                .map(StoredCardEntity::toDomain);
    }

    @Override
    public Optional<StoredCard> find(UUID clientId, UUID token) {
        return cards.findByClientIdAndToken(clientId, token).map(StoredCardEntity::toDomain);
    }

    @Override
    public Optional<UUID> holderOf(UUID clientId, UUID token) {
        return cards.holderOf(clientId, token);
    }

    @Override
    public Optional<StoredCard> findForUpdate(UUID clientId, UUID token) {
        return cards.findLocked(clientId, token).map(StoredCardEntity::toDomain);
    }

    @Override
    public void save(StoredCard card) {
        StoredCardEntity existing = cards.findById(card.token()).orElse(null);
        if (existing == null) {
            cards.save(StoredCardEntity.from(card));
        } else {
            existing.update(card);
        }
    }

    @Override
    public List<StoredCard> browse(UUID clientId, UUID holderId, int size, int page) {
        return cards.findByClientIdAndHolderIdOrderByCreatedAtDescTokenDesc(clientId, holderId,
                PageRequest.of(page, size)).stream().map(StoredCardEntity::toDomain).toList();
    }
}
