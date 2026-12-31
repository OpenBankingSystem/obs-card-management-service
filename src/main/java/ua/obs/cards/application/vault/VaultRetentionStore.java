package ua.obs.cards.application.vault;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.cards.domain.vault.CardPurpose;

/** Retention never needs the PAN, fingerprint, ciphertext or encryption key material. */
public interface VaultRetentionStore {
    record Entry(UUID token, UUID holderId, long version, CardPurpose purpose, YearMonth expiry,
                 Instant revokedAt, String keyId, Instant erasedAt) {}

    List<Entry> review(UUID clientId, YearMonth month, UUID after, int limit);
    Optional<Entry> lock(UUID clientId, UUID token);
    void erase(UUID clientId, Entry entry, UUID policyId, String reason, Instant now);
}
