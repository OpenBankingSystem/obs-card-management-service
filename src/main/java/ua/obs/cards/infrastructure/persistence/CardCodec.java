package ua.obs.cards.infrastructure.persistence;

import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import ua.obs.cards.application.port.WorkflowSerialization;
import ua.obs.cards.domain.card.CardSnapshot;

@Component
public final class CardCodec implements WorkflowSerialization {
    private final ObjectMapper mapper;
    public CardCodec(ObjectMapper mapper) { this.mapper = mapper; }
    @Override
    public String write(Object value) { return mapper.writeValueAsString(value); }
    @Override
    public <T> T read(String json, Class<T> type) { return mapper.readValue(json, type); }
    public CardSnapshot snapshot(CardEntity entity) { return read(entity.snapshotJson(), CardSnapshot.class); }
    public CardEntity apply(CardEntity entity, CardSnapshot value) {
        entity.clientId(value.clientId()); entity.holderId(value.holderId()); entity.accountId(value.accountId());
        entity.providerCode(value.providerCode()); entity.bankCardId(value.bankCardId()); entity.state(value.state().name());
        entity.pendingCommand(value.pendingCommand()); entity.revision(value.revision()); entity.snapshotJson(write(value));
        entity.createdAt(value.createdAt()); entity.updatedAt(value.updatedAt());
        return entity;
    }
}
