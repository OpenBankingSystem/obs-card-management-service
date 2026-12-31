package ua.obs.cards.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.infrastructure.persistence.AesPageCipher;
import ua.obs.cards.infrastructure.persistence.WorkflowKeys;
import ua.obs.cards.infrastructure.vault.VaultProperties;

class CardPagesTest {
    private static final Instant NOW = Instant.parse("2026-10-10T12:00:00Z");
    private final UUID clientId = UUID.randomUUID();
    private final UUID holderId = UUID.randomUUID();
    private final UUID after = UUID.randomUUID();
    private final String actor = "user:" + UUID.randomUUID() + ":profile:" + UUID.randomUUID();
    private final String binding = CardPages.binding(actor, clientId, holderId, 50);
    private final CardPages pages = pagesAt(NOW);

    @Test
    void cursorRoundTripsWithoutExposingIdentifierAndEmptyStartsFirstPage() {
        String first = pages.encode(binding, after);
        String second = pages.encode(binding, after);
        assertThat(first).doesNotContain(after.toString());
        assertThat(second).isNotEqualTo(first);
        assertThat(pages.decode(binding, first)).isEqualTo(after);
        assertThat(pages.decode(binding, second)).isEqualTo(after);
        assertThat(pages.decode(binding, null)).isNull();
        assertThat(pages.decode(binding, "")).isNull();
    }

    @Test
    void actorClientHolderPageSizeAndProfileScopeCannotBeChanged() {
        String token = pages.encode(binding, after);
        List<String> otherBindings = List.of(
                CardPages.binding(actor + ":other-profile", clientId, holderId, 50),
                CardPages.binding("other-user", clientId, holderId, 50),
                CardPages.binding(actor, UUID.randomUUID(), holderId, 50),
                CardPages.binding(actor, clientId, UUID.randomUUID(), 50),
                CardPages.binding(actor, clientId, null, 50),
                CardPages.binding(actor, clientId, holderId, 100));
        for (String otherBinding : otherBindings) {
            assertInvalid(() -> pages.decode(otherBinding, token));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 12, 51})
    void modifiedNoncePayloadOrAuthenticationTagIsRefused(int index) {
        byte[] token = Base64.getUrlDecoder().decode(pages.encode(binding, after));
        token[index] ^= 1;
        String tampered = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        assertInvalid(() -> pages.decode(binding, tampered));
    }

    @Test
    void expirationIsEnforcedAtExactlyFifteenMinutes() {
        String token = pages.encode(binding, after);
        assertThat(pagesAt(NOW.plus(Duration.ofMinutes(15)).minusSeconds(1)).decode(binding, token)).isEqualTo(after);
        assertInvalid(() -> pagesAt(NOW.plus(Duration.ofMinutes(15))).decode(binding, token));
        assertInvalid(() -> pagesAt(NOW.plus(Duration.ofMinutes(16))).decode(binding, token));
    }

    @Test
    void malformedOversizedAndUnknownKeyTokensAreRefused() {
        assertInvalid(() -> pages.decode(binding, "not_base64!"));
        assertInvalid(() -> pages.decode(binding, "a".repeat(101)));
        assertInvalid(() -> pages.decode(binding, Base64.getUrlEncoder().encodeToString(new byte[51])));
        CardPages anotherKey = new CardPages(new AesPageCipher(properties((byte) 2)), Clock.fixed(NOW, ZoneOffset.UTC));
        assertInvalid(() -> anotherKey.decode(binding, pages.encode(binding, after)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 101, Integer.MAX_VALUE})
    void pageSizeCannotBypassTheAllowedRange(int size) {
        assertThatThrownBy(() -> CardPages.binding(actor, clientId, holderId, size))
                .isInstanceOf(CardProblem.class).hasMessage("INVALID_PAGE_SIZE");
    }

    private CardPages pagesAt(Instant time) {
        return new CardPages(new AesPageCipher(properties((byte) 1)), Clock.fixed(time, ZoneOffset.UTC));
    }

    private WorkflowKeys properties(byte fill) {
        VaultProperties vault = new VaultProperties(Map.of("test-key", key((byte) 3)), "test-key", key((byte) 4));
        return new WorkflowKeys(key(fill), key((byte) 5), vault);
    }

    private String key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return Base64.getEncoder().encodeToString(key);
    }

    private void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(CardProblem.class).hasMessage("INVALID_PAGE_TOKEN");
    }
}
