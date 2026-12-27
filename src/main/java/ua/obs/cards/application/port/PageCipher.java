package ua.obs.cards.application.port;

import java.time.Instant;
import java.util.UUID;

public interface PageCipher {
    String encrypt(String binding, UUID after, Instant expiresAt);

    PageCursor decrypt(String binding, String token);
}
