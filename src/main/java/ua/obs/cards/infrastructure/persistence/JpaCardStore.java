package ua.obs.cards.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import ua.obs.cards.application.port.CardStore;
import ua.obs.cards.domain.card.CardSnapshot;

@Repository
public class JpaCardStore implements CardStore {
    private final CardRepository repository;
    private final CardCodec codec;

    public JpaCardStore(CardRepository repository, CardCodec codec) {
        this.repository = repository;
        this.codec = codec;
    }

    @Override
    public Optional<CardSnapshot> find(UUID clientId, UUID cardId) {
        return repository.findByIdAndClientId(cardId, clientId).map(codec::snapshot);
    }

    @Override
    public Optional<CardSnapshot> lock(UUID clientId, UUID cardId) {
        return repository.lock(cardId, clientId).map(codec::snapshot);
    }

    @Override
    public List<CardSnapshot> browse(UUID clientId, UUID holderId, UUID after, int size) {
        return repository.page(clientId, holderId, after, PageRequest.of(0, size)).stream()
                .map(codec::snapshot).toList();
    }

    @Override
    public void save(CardSnapshot snapshot) {
        CardEntity entity = repository.findByIdAndClientId(snapshot.id(), snapshot.clientId())
                .orElseGet(() -> new CardEntity(snapshot.id()));
        repository.saveAndFlush(codec.apply(entity, snapshot));
    }
}
