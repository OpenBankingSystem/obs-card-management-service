package ua.obs.cards.domain.vault;

import java.time.Instant;
import java.time.YearMonth;
import java.util.Objects;
import java.util.UUID;
import ua.obs.cards.domain.CardProblem;

public final class StoredCard {
    private final UUID token;
    private final UUID clientId;
    private final UUID holderId;
    private final String fingerprint;
    private final String maskedPan;
    private final YearMonth expiry;
    private final CardPurpose purpose;
    private final Instant createdAt;
    private EncryptedCardData encryptedData;
    private CardState state;
    private Instant confirmedAt;
    private Instant revokedAt;
    private Instant updatedAt;

    private StoredCard(UUID token, UUID clientId, UUID holderId, String fingerprint, String maskedPan,
            YearMonth expiry, CardPurpose purpose, EncryptedCardData encryptedData, CardState state,
            Instant createdAt, Instant confirmedAt, Instant revokedAt, Instant updatedAt) {
        this.token = Objects.requireNonNull(token);
        this.clientId = Objects.requireNonNull(clientId);
        this.holderId = Objects.requireNonNull(holderId);
        boolean tombstone = state == CardState.REVOKED && revokedAt != null && encryptedData == null
                && fingerprint == null && maskedPan == null && expiry == null;
        this.fingerprint = tombstone ? null : Objects.requireNonNull(fingerprint);
        this.maskedPan = tombstone ? null : Objects.requireNonNull(maskedPan);
        this.expiry = tombstone ? null : Objects.requireNonNull(expiry);
        this.purpose = Objects.requireNonNull(purpose);
        this.encryptedData = tombstone ? null : Objects.requireNonNull(encryptedData);
        this.state = Objects.requireNonNull(state);
        this.createdAt = Objects.requireNonNull(createdAt);
        this.confirmedAt = confirmedAt;
        this.revokedAt = revokedAt;
        this.updatedAt = Objects.requireNonNull(updatedAt);
    }

    public static StoredCard register(UUID token, UUID clientId, UUID holderId, String fingerprint,
            String maskedPan, YearMonth expiry, CardPurpose purpose, EncryptedCardData encryptedData,
            Instant now) {
        return new StoredCard(token, clientId, holderId, fingerprint, maskedPan, expiry, purpose,
                encryptedData, CardState.REGISTERED, now, null, null, now);
    }

    public static StoredCard restore(UUID token, UUID clientId, UUID holderId, String fingerprint,
            String maskedPan, YearMonth expiry, CardPurpose purpose, EncryptedCardData encryptedData,
            CardState state, Instant createdAt, Instant confirmedAt, Instant revokedAt, Instant updatedAt) {
        return new StoredCard(token, clientId, holderId, fingerprint, maskedPan, expiry, purpose,
                encryptedData, state, createdAt, confirmedAt, revokedAt, updatedAt);
    }

    public boolean confirm(Instant now) {
        requireAvailable();
        if (state == CardState.CONFIRMED) {
            return false;
        }
        state = CardState.CONFIRMED;
        confirmedAt = now;
        updatedAt = now;
        return true;
    }

    public boolean revoke(Instant now) {
        if (state == CardState.REVOKED) {
            return false;
        }
        state = CardState.REVOKED;
        revokedAt = now;
        updatedAt = now;
        return true;
    }

    public void replaceEncryption(EncryptedCardData replacement, Instant now) {
        requireAvailable();
        encryptedData = Objects.requireNonNull(replacement);
        updatedAt = now;
    }

    public void requireMatchingDetails(YearMonth requestedExpiry, CardPurpose requestedPurpose) {
        if (!expiry.equals(requestedExpiry) || purpose != requestedPurpose) {
            throw new CardProblem(409, "STORED_CARD_DETAILS_CONFLICT");
        }
    }

    public void requireAvailable() {
        if (state == CardState.REVOKED) {
            throw new CardProblem(410, "STORED_CARD_REVOKED");
        }
    }

    public void requireUsableAt(YearMonth currentMonth) {
        requireAvailable();
        if (state != CardState.CONFIRMED) {
            throw new CardProblem(409, "STORED_CARD_NOT_CONFIRMED");
        }
        if (purpose.requiresCurrentExpiry() && expiry.isBefore(currentMonth)) {
            throw new CardProblem(409, "STORED_CARD_EXPIRED");
        }
    }

    public UUID token() { return token; }
    public UUID clientId() { return clientId; }
    public UUID holderId() { return holderId; }
    public String fingerprint() { return fingerprint; }
    public String maskedPan() { return maskedPan; }
    public YearMonth expiry() { return expiry; }
    public CardPurpose purpose() { return purpose; }
    public EncryptedCardData encryptedData() { return encryptedData; }
    public CardState state() { return state; }
    public Instant createdAt() { return createdAt; }
    public Instant confirmedAt() { return confirmedAt; }
    public Instant revokedAt() { return revokedAt; }
    public Instant updatedAt() { return updatedAt; }

    @Override
    public String toString() {
        return "StoredCard[token=" + token + ", clientId=" + clientId + ", holderId=" + holderId
                + ", state=" + state + ", data=REDACTED]";
    }
}
