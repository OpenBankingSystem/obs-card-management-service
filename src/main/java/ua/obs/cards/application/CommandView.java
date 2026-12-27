package ua.obs.cards.application;

import java.time.Instant;
import java.util.UUID;
import ua.obs.cards.domain.card.CardAction;

public record CommandView(UUID id, UUID cardId, CardAction action, String status, String bankRequestId,
                          String rejectionCode, int attempts, Instant createdAt, Instant updatedAt) { }
