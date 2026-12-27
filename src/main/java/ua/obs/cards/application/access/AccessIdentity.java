package ua.obs.cards.application.access;

import java.util.Objects;
import java.util.UUID;

/** Corporate identity resolved by Auth, never from request parameters or headers. */
public record AccessIdentity(UUID userId, UUID sessionId, UUID profileId, UUID clientId) {
    public AccessIdentity {
        Objects.requireNonNull(userId);
        Objects.requireNonNull(sessionId);
        Objects.requireNonNull(profileId);
        Objects.requireNonNull(clientId);
    }
}
