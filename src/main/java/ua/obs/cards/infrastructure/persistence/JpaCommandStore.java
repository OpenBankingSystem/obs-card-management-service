package ua.obs.cards.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import ua.obs.cards.application.port.CardCommand;
import ua.obs.cards.application.port.CommandStore;

@Repository
public class JpaCommandStore implements CommandStore {
    private final CommandRepository repository;

    public JpaCommandStore(CommandRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<CardCommand> replay(UUID clientId, String actor, String idempotencyKey) {
        return repository.findByClientIdAndActorAndIdempotencyKey(clientId, actor, idempotencyKey)
                .map(CardCommandMapper::toModel);
    }

    @Override
    public Optional<CardCommand> progress(UUID clientId, UUID cardId, UUID commandId) {
        return repository.findByIdAndCardIdAndClientId(commandId, cardId, clientId).map(CardCommandMapper::toModel);
    }

    @Override
    public Optional<CardCommand> lock(UUID clientId, UUID commandId) {
        return repository.lock(commandId, clientId).map(CardCommandMapper::toModel);
    }

    @Override
    public Optional<CardCommand> claimDue(Instant now) {
        List<UUID> ids = repository.claimDue(now);
        if (ids.isEmpty()) {
            return Optional.empty();
        }
        return repository.findById(ids.getFirst()).map(CardCommandMapper::toModel);
    }

    @Override
    public void save(CardCommand command) {
        CardCommandEntity entity = repository.findById(command.id())
                .orElseGet(() -> new CardCommandEntity(command.id()));
        repository.saveAndFlush(CardCommandMapper.apply(entity, command));
    }
}
