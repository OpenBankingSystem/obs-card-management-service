package ua.obs.cards.application;

import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.port.PageCipher;
import ua.obs.cards.application.port.PageCursor;
import ua.obs.cards.domain.CardProblem;

@Component
public final class CardPages {
    private final PageCipher cipher;
    private final Clock clock;
    public CardPages(PageCipher cipher, Clock clock) {
        this.cipher = cipher; this.clock = clock;
    }
    public String encode(String binding, UUID after) {
        return cipher.encrypt(binding, after, clock.instant().plusSeconds(900));
    }
    public UUID decode(String binding, String token) {
        if (token == null || token.isEmpty()) return null;
        PageCursor cursor = cipher.decrypt(binding, token);
        if (clock.instant().getEpochSecond() >= cursor.expiresAt().getEpochSecond())
            throw new CardProblem(400, "INVALID_PAGE_TOKEN");
        return cursor.after();
    }
    public static String binding(String actor, UUID clientId, UUID holderId, int size) {
        if (size < 1 || size > 100) throw new CardProblem(400, "INVALID_PAGE_SIZE");
        return actor + ":" + clientId + ":" + holderId + ":" + size;
    }
}
