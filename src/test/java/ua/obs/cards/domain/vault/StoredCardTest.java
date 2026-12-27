package ua.obs.cards.domain.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StoredCardTest {
    @Test
    void confirmationAndRevocationAreIdempotentAndRevocationIsFinal() {
        Instant registeredAt = Instant.parse("2026-10-10T12:00:00Z");
        Instant confirmedAt = registeredAt.plusSeconds(5);
        Instant revokedAt = confirmedAt.plusSeconds(5);
        StoredCard card = StoredCard.register(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "fingerprint", "************1111", YearMonth.of(2027, 10), CardPurpose.BOTH,
                new EncryptedCardData("one", new byte[12], new byte[36]), registeredAt);

        assertThat(card.confirm(confirmedAt)).isTrue();
        assertThat(card.confirm(confirmedAt.plusSeconds(1))).isFalse();
        assertThat(card.confirmedAt()).isEqualTo(confirmedAt);
        assertThat(card.revoke(revokedAt)).isTrue();
        assertThat(card.revoke(revokedAt.plusSeconds(1))).isFalse();
        assertThat(card.revokedAt()).isEqualTo(revokedAt);
        assertThat(card.state()).isEqualTo(CardState.REVOKED);
        assertThatThrownBy(() -> card.confirm(revokedAt)).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(card::requireAvailable).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> card.replaceEncryption(
                new EncryptedCardData("two", new byte[12], new byte[36]), revokedAt))
                .hasMessage("STORED_CARD_REVOKED");
    }
}
