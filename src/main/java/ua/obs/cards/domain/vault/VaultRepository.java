package ua.obs.cards.domain.vault;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VaultRepository {
    void lockOwner(UUID clientId, UUID holderId);

    Optional<StoredCard> findByFingerprint(UUID clientId, UUID holderId, String fingerprint);

    Optional<StoredCard> find(UUID clientId, UUID token);

    Optional<UUID> holderOf(UUID clientId, UUID token);

    Optional<StoredCard> findForUpdate(UUID clientId, UUID token);

    void save(StoredCard card);

    List<StoredCard> browse(UUID clientId, UUID holderId, int size, int page);
}
