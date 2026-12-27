package ua.obs.cards.domain.vault;

import java.time.Instant;
import java.util.UUID;

public record VaultAuditEvent(UUID eventId, UUID clientId, UUID holderId, UUID token,
        VaultAuditAction action, Instant occurredAt, String previousKeyId, String activeKeyId,
        String actor, UUID relatedToken) {
}
