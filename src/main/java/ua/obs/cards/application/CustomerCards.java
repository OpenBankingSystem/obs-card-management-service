package ua.obs.cards.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.CardAccess;
import ua.obs.cards.domain.card.*;

@Service
public final class CustomerCards {
    private final CardRegistry registry;
    private final CardAccess access;
    private final CardPages pages;
    public CustomerCards(CardRegistry registry, CardAccess access, CardPages pages) {
        this.registry = registry; this.access = access; this.pages = pages;
    }
    public AcceptedCommand order(AccessIdentity identity, String key, IssuanceDetails details) {
        access.require(identity, "ISSUE", "CARDS", identity.clientId().toString());
        access.require(identity, "ISSUE", "ACCOUNT", details.accountId().toString());
        return registry.order(identity.clientId(), actor(identity), key, details);
    }
    public AcceptedCommand requestChange(AccessIdentity identity, UUID cardId, String key, long revision, CardMutation mutation) {
        access.require(identity, "MANAGE", "CARD", cardId.toString());
        return registry.requestChange(identity.clientId(), cardId, actor(identity), key, revision, mutation);
    }
    public CardSnapshot inspect(AccessIdentity identity, UUID id) {
        access.require(identity, "READ", "CARD", id.toString());
        return registry.inspect(identity.clientId(), id);
    }
    public CommandView progress(AccessIdentity identity, UUID cardId, UUID id) {
        access.require(identity, "READ", "CARD", cardId.toString());
        return registry.progress(identity.clientId(), cardId, id);
    }
    public CardPage browse(AccessIdentity identity, UUID holderId, int size, String token) {
        access.require(identity, "READ", "CARDS", identity.clientId().toString());
        String binding = CardPages.binding(actor(identity) + ":" + identity.profileId() + ":" + identity.sessionId(), identity.clientId(), holderId, size);
        UUID after = pages.decode(binding, token);
        List<CardSnapshot> candidates = registry.browse(identity.clientId(), holderId, after, size);
        List<CardSnapshot> visible = candidates.stream().filter(card -> access.allowed(identity, "READ", "CARD", card.id().toString())).toList();
        String next = candidates.size() == size ? pages.encode(binding, candidates.getLast().id()) : "";
        return new CardPage(visible, next);
    }
    private static String actor(AccessIdentity identity) { return "user:" + identity.userId(); }
}
