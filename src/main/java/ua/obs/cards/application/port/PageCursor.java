package ua.obs.cards.application.port;

import java.time.Instant;
import java.util.UUID;

public record PageCursor(UUID after, Instant expiresAt) {
}
