package ua.obs.cards.domain.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.YearMonth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ua.obs.cards.domain.CardProblem;

class CardDetailsTest {
    private static final YearMonth CURRENT = YearMonth.of(2026, 10);

    @ParameterizedTest
    @ValueSource(strings = {"100000000008", "4111111111111111", "378282246310005", "1000000000000000009"})
    void acceptsAsciiNumbersAtSupportedLengthBoundaries(String pan) {
        assertThatCode(() -> CardDetails.validate(pan, CURRENT, CardPurpose.BOTH, CURRENT))
                .doesNotThrowAnyException();
        assertThat(CardDetails.mask(pan)).isEqualTo("************" + pan.substring(pan.length() - 4));
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111112", "4111 1111 1111 1111", "4111-1111-1111-1111",
            "４１１１１１１１１１１１１１１１", "000000000000", "12345678901", "12345678901234567890"})
    void rejectsInvalidNumbersWithoutIncludingTheInput(String pan) {
        assertThatThrownBy(() -> CardDetails.validate(pan, CURRENT, CardPurpose.DEBIT, CURRENT))
                .isInstanceOf(CardProblem.class).hasMessage("INVALID_CARD_NUMBER")
                .hasMessageNotContaining(pan);
    }

    @Test
    void debitAndBothRequireCurrentExpiryButCreditCanUseAnExpiredCard() {
        YearMonth expired = CURRENT.minusMonths(1);
        assertThatThrownBy(() -> CardDetails.validate("4111111111111111", expired, CardPurpose.DEBIT, CURRENT))
                .isInstanceOf(CardProblem.class).hasMessage("EXPIRED_DEBIT_CARD");
        assertThatThrownBy(() -> CardDetails.validate("4111111111111111", expired, CardPurpose.BOTH, CURRENT))
                .isInstanceOf(CardProblem.class).hasMessage("EXPIRED_DEBIT_CARD");
        assertThatCode(() -> CardDetails.validate("4111111111111111", expired, CardPurpose.CREDIT, CURRENT))
                .doesNotThrowAnyException();
        assertThatCode(() -> CardDetails.validate("4111111111111111", CURRENT, CardPurpose.DEBIT, CURRENT))
                .doesNotThrowAnyException();
    }

    @Test
    void requiresAllCardDetails() {
        assertThatThrownBy(() -> CardDetails.validate(null, CURRENT, CardPurpose.DEBIT, CURRENT))
                .hasMessage("INVALID_CARD_NUMBER");
        assertThatThrownBy(() -> CardDetails.validate("4111111111111111", null, CardPurpose.DEBIT, CURRENT))
                .hasMessage("INVALID_CARD_EXPIRY");
        assertThatThrownBy(() -> CardDetails.validate("4111111111111111", CURRENT, null, CURRENT))
                .hasMessage("INVALID_CARD_PURPOSE");
    }
}
