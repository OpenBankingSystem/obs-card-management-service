package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.CardState;
import ua.obs.cards.domain.vault.EncryptedCardData;
import ua.obs.cards.domain.vault.StoredCard;

@Entity
@Table(name = "vault_card", schema = "cards")
public class StoredCardEntity {
    @Id
    @Column(name = "token", nullable = false, updatable = false)
    private UUID token;
    @Column(name = "client_id", nullable = false, updatable = false)
    private UUID clientId;
    @Column(name = "holder_id", nullable = false, updatable = false)
    private UUID holderId;
    @Column(name = "pan_fingerprint", nullable = false, updatable = false, length = 64)
    private String fingerprint;
    @Column(name = "masked_pan", nullable = false, updatable = false, length = 16)
    private String maskedPan;
    @Column(name = "expiry_month", nullable = false, updatable = false, length = 7)
    private String expiry;
    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, updatable = false, length = 16)
    private CardPurpose purpose;
    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private CardState state;
    @Column(name = "encryption_key_id", nullable = false, length = 64)
    private String encryptionKeyId;
    @Column(name = "encryption_nonce", nullable = false)
    private byte[] encryptionNonce;
    @Column(name = "encrypted_card_data", nullable = false)
    private byte[] encryptedCardData;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "confirmed_at")
    private Instant confirmedAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Version
    @Column(name = "version", nullable = false)
    private long version;

    protected StoredCardEntity() {
    }

    static StoredCardEntity from(StoredCard card) {
        StoredCardEntity entity = new StoredCardEntity();
        entity.token = card.token();
        entity.clientId = card.clientId();
        entity.holderId = card.holderId();
        entity.fingerprint = card.fingerprint();
        entity.maskedPan = card.maskedPan();
        entity.expiry = card.expiry().toString();
        entity.purpose = card.purpose();
        entity.createdAt = card.createdAt();
        entity.update(card);
        return entity;
    }

    void update(StoredCard card) {
        state = card.state();
        encryptionKeyId = card.encryptedData().keyId();
        encryptionNonce = card.encryptedData().nonce();
        encryptedCardData = card.encryptedData().ciphertext();
        confirmedAt = card.confirmedAt();
        revokedAt = card.revokedAt();
        updatedAt = card.updatedAt();
    }

    StoredCard toDomain() {
        return StoredCard.restore(token, clientId, holderId, fingerprint, maskedPan, YearMonth.parse(expiry),
                purpose, new EncryptedCardData(encryptionKeyId, encryptionNonce, encryptedCardData), state,
                createdAt, confirmedAt, revokedAt, updatedAt);
    }

    @Override
    public String toString() {
        return "StoredCardEntity[token=" + token + ", data=REDACTED]";
    }
}
