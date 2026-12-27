package ua.obs.cards.application.port;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import ua.obs.cards.domain.card.CardSnapshot;

public interface CardStore {
    Optional<CardSnapshot> find(UUID clientId, UUID cardId);

    Optional<CardSnapshot> lock(UUID clientId, UUID cardId);

    List<CardSnapshot> browse(UUID clientId, UUID holderId, UUID after, int size);

    void save(CardSnapshot snapshot);
}
