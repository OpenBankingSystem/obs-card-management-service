package ua.obs.cards.application.port;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CommandStore {
    Optional<CardCommand> replay(UUID clientId, String actor, String idempotencyKey);

    Optional<CardCommand> progress(UUID clientId, UUID cardId, UUID commandId);

    Optional<CardCommand> lock(UUID clientId, UUID commandId);

    Optional<CardCommand> claimDue(Instant now);

    void save(CardCommand command);
}
