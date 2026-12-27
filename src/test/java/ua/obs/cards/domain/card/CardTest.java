package ua.obs.cards.domain.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ua.obs.cards.domain.CardProblem;

class CardTest {
    private static final Instant NOW = Instant.parse("2026-10-10T12:00:00Z");
    private static final YearMonth EXPIRY = YearMonth.of(2030, 12);
    private static final WalletEnrollment WALLET = new WalletEnrollment("GOOGLE_PAY", "device-1");

    @Test
    void issuanceKeepsCardOrderedUntilBankConfirmationAndAllowsOnlyOnePendingCommand() {
        Card card = orderedCard();
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, 0, CardMutation.issuance(), NOW.plusSeconds(1));
        CardSnapshot reserved = card.snapshot();
        assertThat(reserved.state()).isEqualTo(CardState.ORDERED);
        assertThat(reserved.controls()).isEqualTo(CardControls.secureDefaults());
        assertThat(reserved.pendingCommand()).isEqualTo(commandId);
        assertThat(reserved.bankCardId()).isNull();
        assertThat(reserved.vaultToken()).isNull();
        assertProblem(() -> card.reserve(UUID.randomUUID(), reserved.revision(), CardMutation.issuance(), NOW),
                "CARD_COMMAND_PENDING");
        assertThat(card.snapshot()).isEqualTo(reserved);
        card.finish(commandId, CardMutation.issuance(), issuedCompletion(CardState.ACTIVE), NOW.plusSeconds(2));
        assertThat(card.snapshot().state()).isEqualTo(CardState.ACTIVE);
        assertThat(card.snapshot().pendingCommand()).isNull();
        assertThat(card.snapshot().bankCardId()).isEqualTo("bank-card-1");
        assertThat(card.snapshot().maskedPan()).isEqualTo("************1111");
        assertThat(card.snapshot().revision()).isEqualTo(2);
    }

    @Test
    void staleRevisionAndUnrelatedConfirmationCannotMutateCard() {
        Card card = activeCard();
        CardSnapshot before = card.snapshot();
        CardMutation suspend = mutation(CardAction.SUSPEND);
        assertProblem(() -> card.reserve(UUID.randomUUID(), before.revision() - 1, suspend, NOW), "REVISION_CONFLICT");
        assertThat(card.snapshot()).isEqualTo(before);
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, before.revision(), suspend, NOW);
        CardSnapshot reserved = card.snapshot();
        assertProblem(() -> card.finish(UUID.randomUUID(), suspend, noCardData(), NOW), "COMMAND_NOT_CURRENT");
        assertProblem(() -> card.decline(UUID.randomUUID(), CardAction.SUSPEND, NOW), "COMMAND_NOT_CURRENT");
        assertThat(card.snapshot()).isEqualTo(reserved);
    }

    @Test
    void aNullCommandCannotReserveOrCompleteAnUnreservedCard() {
        Card card = activeCard();
        CardSnapshot before = card.snapshot();
        CardMutation suspend = mutation(CardAction.SUSPEND);
        assertThatThrownBy(() -> card.reserve(null, before.revision(), suspend, NOW)).isInstanceOf(CardProblem.class);
        assertProblem(() -> card.finish(null, suspend, noCardData(), NOW), "COMMAND_NOT_CURRENT");
        assertProblem(() -> card.decline(null, CardAction.ISSUE, NOW), "COMMAND_NOT_CURRENT");
        assertThat(card.snapshot()).isEqualTo(before);
    }

    @Test
    void rejectedIssuanceEndsInDeclinedStateAndCannotBeReused() {
        Card card = orderedCard();
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, card.snapshot().revision(), CardMutation.issuance(), NOW);
        card.decline(commandId, CardAction.ISSUE, NOW.plusSeconds(1));
        assertThat(card.snapshot().state()).isEqualTo(CardState.DECLINED);
        assertThat(card.snapshot().pendingCommand()).isNull();
        assertProblem(() -> card.reserve(UUID.randomUUID(), card.snapshot().revision(), CardMutation.issuance(), NOW),
                "CARD_TERMINAL_STATE");
    }

    @Test
    void requestedAndRejectedControlsPreserveConfirmedControls() {
        Card card = activeCard();
        CardControls original = card.snapshot().controls();
        CardControls replacement = new CardControls(true, true, true);
        CardMutation change = new CardMutation(CardAction.UPDATE_CONTROLS, null, replacement, null, null);
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, card.snapshot().revision(), change, NOW);
        assertThat(card.snapshot().controls()).isEqualTo(original);
        card.decline(commandId, change.action(), NOW.plusSeconds(1));
        assertThat(card.snapshot().controls()).isEqualTo(original);
        assertThat(card.snapshot().state()).isEqualTo(CardState.ACTIVE);
        assertThat(card.snapshot().pendingCommand()).isNull();
        confirm(card, change, noCardData());
        assertThat(card.snapshot().controls()).isEqualTo(replacement);
    }

    @Test
    void limitsChangeOnlyAfterConfirmationAndRejectionKeepsExistingLimits() {
        Card card = activeCard();
        List<CardLimit> initial = List.of(limit("ONLINE", "UAH", 100_00L));
        confirm(card, new CardMutation(CardAction.UPDATE_LIMITS, null, null, initial, null), noCardData());
        CardMutation change = new CardMutation(CardAction.UPDATE_LIMITS, null, null,
                List.of(limit("ONLINE", "UAH", 200_00L)), null);
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, card.snapshot().revision(), change, NOW);
        assertThat(card.snapshot().limits()).isEqualTo(initial);
        card.decline(commandId, change.action(), NOW.plusSeconds(1));
        assertThat(card.snapshot().limits()).isEqualTo(initial);
        confirm(card, change, noCardData());
        assertThat(card.snapshot().limits()).extracting(CardLimit::amountMinor).containsExactly(200_00L);
    }

    @Test
    void duplicateNullAndMismatchedCurrencyLimitsFailBeforeReservation() {
        CardLimit limit = limit("ONLINE", "UAH", 100_00L);
        assertProblem(() -> new CardMutation(CardAction.UPDATE_LIMITS, null, null, List.of(limit, limit), null),
                "DUPLICATE_OR_INVALID_LIMIT");
        assertProblem(() -> new CardMutation(CardAction.UPDATE_LIMITS, null, null, Arrays.asList(limit, null), null),
                "DUPLICATE_OR_INVALID_LIMIT");
        assertProblem(() -> new CardLimit("ONLINE", "DAY", "ZZZ", 100L, null), "INVALID_CURRENCY");
        assertProblem(() -> new CardLimit("ONLINE", "DAY", "UAH", -1L, null), "INVALID_CARD_LIMIT");
        Card card = activeCard();
        CardSnapshot before = card.snapshot();
        CardMutation differentCurrency = new CardMutation(CardAction.UPDATE_LIMITS, null, null,
                List.of(limit("ONLINE", "USD", 100L)), null);
        assertProblem(() -> card.reserve(UUID.randomUUID(), before.revision(), differentCurrency, NOW),
                "LIMIT_CURRENCY_MISMATCH");
        assertThat(card.snapshot()).isEqualTo(before);
    }

    @Test
    void incorrectBankIdentityOrStateKeepsCurrentStateAndPendingCommand() {
        Card card = activeCard();
        UUID commandId = UUID.randomUUID();
        CardMutation suspend = mutation(CardAction.SUSPEND);
        card.reserve(commandId, card.snapshot().revision(), suspend, NOW);
        CardSnapshot reserved = card.snapshot();
        assertProblem(() -> card.finish(commandId, suspend,
                new CardCompletion("other-bank-card", CardState.SUSPENDED, null, null, null, null), NOW),
                "BANK_CARD_REFERENCE_MISMATCH");
        assertProblem(() -> card.finish(commandId, suspend,
                new CardCompletion("bank-card-1", CardState.ACTIVE, null, null, null, null), NOW),
                "BANK_CARD_STATE_MISMATCH");
        assertThat(card.snapshot()).isEqualTo(reserved);
        card.finish(commandId, suspend,
                new CardCompletion("bank-card-1", CardState.SUSPENDED, null, null, null, null), NOW);
        assertThat(card.snapshot().state()).isEqualTo(CardState.SUSPENDED);
    }

    @Test
    void fullPanOrMissingExpiryCannotBeAcceptedAsIssuedMetadata() {
        Card card = orderedCard();
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, 0, CardMutation.issuance(), NOW);
        CardSnapshot reserved = card.snapshot();
        assertProblem(() -> card.finish(commandId, CardMutation.issuance(),
                new CardCompletion("bank-card-1", CardState.ACTIVE, "4111111111111111", EXPIRY, null, null), NOW),
                "INVALID_BANK_CARD_DATA");
        assertProblem(() -> card.finish(commandId, CardMutation.issuance(),
                new CardCompletion("bank-card-1", CardState.ACTIVE, "************1111", null, null, null), NOW),
                "INVALID_BANK_CARD_DATA");
        assertThat(card.snapshot()).isEqualTo(reserved);
    }

    @Test
    void inactiveCardNeedsBankActivationBeforeSuspensionOrWalletProvisioning() {
        Card card = issuedCard(CardState.INACTIVE);
        assertProblem(() -> card.reserve(UUID.randomUUID(), card.snapshot().revision(), mutation(CardAction.SUSPEND), NOW),
                "CARD_ACTION_NOT_ALLOWED");
        assertProblem(() -> card.reserve(UUID.randomUUID(), card.snapshot().revision(), walletMutation(CardAction.PROVISION_WALLET), NOW),
                "CARD_ACTION_NOT_ALLOWED");
        confirm(card, mutation(CardAction.ACTIVATE), noCardData());
        assertThat(card.snapshot().state()).isEqualTo(CardState.ACTIVE);
        confirm(card, mutation(CardAction.SUSPEND), noCardData());
        assertThat(card.snapshot().state()).isEqualTo(CardState.SUSPENDED);
        confirm(card, mutation(CardAction.RESUME), noCardData());
        assertThat(card.snapshot().state()).isEqualTo(CardState.ACTIVE);
    }

    @Test
    void walletProvisioningRequiresBankReferenceAndTransitionsOnlyAfterConfirmation() {
        Card card = activeCard();
        UUID commandId = UUID.randomUUID();
        CardMutation provision = walletMutation(CardAction.PROVISION_WALLET);
        card.reserve(commandId, card.snapshot().revision(), provision, NOW);
        assertThat(card.snapshot().wallets()).isEmpty();
        assertProblem(() -> card.finish(commandId, provision, noCardData(), NOW), "INVALID_WALLET_REFERENCE");
        assertThat(card.snapshot().wallets()).isEmpty();
        card.finish(commandId, provision, walletCompletion(), NOW.plusSeconds(1));
        assertThat(card.snapshot().wallets()).singleElement().satisfies(token -> {
            assertThat(token.state()).isEqualTo("ACTIVE");
            assertThat(token.enrollment()).isEqualTo(WALLET);
            assertThat(token.reference()).isEqualTo("wallet-token-1");
        });
        assertProblem(() -> card.reserve(UUID.randomUUID(), card.snapshot().revision(), provision, NOW),
                "CARD_ACTION_NOT_ALLOWED");
        confirm(card, walletMutation(CardAction.SUSPEND_WALLET), noCardData());
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsExactly("SUSPENDED");
        UUID resumeId = UUID.randomUUID();
        CardMutation resume = walletMutation(CardAction.RESUME_WALLET);
        card.reserve(resumeId, card.snapshot().revision(), resume, NOW);
        card.decline(resumeId, resume.action(), NOW);
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsExactly("SUSPENDED");
        confirm(card, resume, noCardData());
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsExactly("ACTIVE");
        confirm(card, walletMutation(CardAction.REMOVE_WALLET), noCardData());
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsExactly("REMOVED");
    }

    @Test
    void closeAndReplacementRemoveOldWalletTokens() {
        Card card = activeCard();
        confirm(card, walletMutation(CardAction.PROVISION_WALLET), walletCompletion());
        UUID oldVaultToken = card.snapshot().vaultToken();
        UUID replacementToken = UUID.randomUUID();
        confirm(card, mutation(CardAction.REPLACE),
                new CardCompletion("bank-card-2", CardState.INACTIVE, "************2222", EXPIRY.plusYears(2), replacementToken, null));
        assertThat(card.snapshot().bankCardId()).isEqualTo("bank-card-2");
        assertThat(card.snapshot().vaultToken()).isEqualTo(replacementToken).isNotEqualTo(oldVaultToken);
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsExactly("REMOVED");
        confirm(card, mutation(CardAction.ACTIVATE), noCardData());
        confirm(card, walletMutation(CardAction.PROVISION_WALLET), walletCompletion());
        confirm(card, mutation(CardAction.CLOSE), noCardData());
        assertThat(card.snapshot().state()).isEqualTo(CardState.CLOSED);
        assertThat(card.snapshot().wallets()).extracting(WalletToken::state).containsOnly("REMOVED");
        assertProblem(() -> card.reserve(UUID.randomUUID(), card.snapshot().revision(), mutation(CardAction.RESUME), NOW),
                "CARD_TERMINAL_STATE");
    }

    @ParameterizedTest
    @EnumSource(value = CardAction.class, names = {"SUSPEND", "CLOSE", "REPLACE"})
    void rejectedLifecycleChangePreservesConfirmedIdentityStateAndWallets(CardAction action) {
        Card card = activeCard();
        confirm(card, walletMutation(CardAction.PROVISION_WALLET), walletCompletion());
        CardSnapshot before = card.snapshot();
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, before.revision(), mutation(action), NOW);
        card.decline(commandId, action, NOW.plusSeconds(1));
        assertThat(card.snapshot().state()).isEqualTo(before.state());
        assertThat(card.snapshot().bankCardId()).isEqualTo(before.bankCardId());
        assertThat(card.snapshot().vaultToken()).isEqualTo(before.vaultToken());
        assertThat(card.snapshot().wallets()).isEqualTo(before.wallets());
        assertThat(card.snapshot().pendingCommand()).isNull();
    }

    private Card orderedCard() {
        IssuanceDetails details = new IssuanceDetails(UUID.randomUUID(), UUID.randomUUID(), "TEST_BANK", "debit",
                CardForm.PHYSICAL, "PERSON NAME");
        return Card.order(UUID.randomUUID(), UUID.randomUUID(), details, "bank-account-1", "UAH", NOW);
    }

    private Card activeCard() {
        return issuedCard(CardState.ACTIVE);
    }

    private Card issuedCard(CardState state) {
        Card card = orderedCard();
        confirm(card, CardMutation.issuance(), issuedCompletion(state));
        return card;
    }

    private CardCompletion issuedCompletion(CardState state) {
        return new CardCompletion("bank-card-1", state, "************1111", EXPIRY, UUID.randomUUID(), null);
    }

    private CardMutation mutation(CardAction action) {
        return new CardMutation(action, null, null, null, null);
    }

    private CardMutation walletMutation(CardAction action) {
        return new CardMutation(action, null, null, null, WALLET);
    }

    private CardCompletion walletCompletion() {
        return new CardCompletion(null, null, null, null, null, "wallet-token-1");
    }

    private CardCompletion noCardData() {
        return new CardCompletion(null, null, null, null, null, null);
    }

    private CardLimit limit(String category, String currency, long amount) {
        return new CardLimit(category, "DAY", currency, amount, 10);
    }

    private void confirm(Card card, CardMutation mutation, CardCompletion completion) {
        UUID commandId = UUID.randomUUID();
        card.reserve(commandId, card.snapshot().revision(), mutation, NOW.plusSeconds(1));
        card.finish(commandId, mutation, completion, NOW.plusSeconds(2));
    }

    private void assertProblem(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(CardProblem.class).hasMessage(code);
    }
}
