package ua.obs.cards.application.port;

import java.time.Instant;
import java.util.UUID;

public interface WorkflowLocks {
    void lockReplay(UUID clientId, String actor, String idempotencyKey);

    void audit(UUID cardId, UUID commandId, String actor, String event, Instant occurredAt);
}
