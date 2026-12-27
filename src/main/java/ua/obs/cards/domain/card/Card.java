package ua.obs.cards.domain.card;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import ua.obs.cards.domain.CardProblem;

/** Bank-owned lifecycle. A requested change takes effect only after bank confirmation. */
public final class Card {
    private CardSnapshot value;

    private Card(CardSnapshot value) { this.value = value; }

    public static Card order(UUID id, UUID clientId, IssuanceDetails details, String bankAccountId,
                             String currency, Instant now) {
        Objects.requireNonNull(id);
        Objects.requireNonNull(clientId);
        return new Card(new CardSnapshot(id, clientId, details.holderId(), details.accountId(), details.providerCode(),
                bankAccountId, currency, details.productCode(), details.form(), details.holderName(), null, null,
                null, null, CardState.ORDERED, CardControls.secureDefaults(), List.of(), List.of(), null, 0, now, now));
    }

    public static Card restore(CardSnapshot snapshot) { return new Card(snapshot); }
    public CardSnapshot snapshot() { return value; }

    public void reserve(UUID commandId, long expectedRevision, CardMutation mutation, Instant now) {
        if (commandId == null) throw new CardProblem(400, "INVALID_COMMAND_ID");
        if (expectedRevision != value.revision()) throw new CardProblem(409, "REVISION_CONFLICT");
        if (value.pendingCommand() != null) throw new CardProblem(409, "CARD_COMMAND_PENDING");
        if (value.state() == CardState.CLOSED || value.state() == CardState.DECLINED)
            throw new CardProblem(409, "CARD_TERMINAL_STATE");
        boolean allowed = switch (mutation.action()) {
            case ISSUE -> value.state() == CardState.ORDERED;
            case ACTIVATE -> value.state() == CardState.INACTIVE;
            case SUSPEND -> value.state() == CardState.ACTIVE;
            case RESUME -> value.state() == CardState.SUSPENDED;
            case CLOSE, UPDATE_CONTROLS, UPDATE_LIMITS -> value.state() != CardState.ORDERED;
            case REPLACE -> value.state() == CardState.ACTIVE || value.state() == CardState.SUSPENDED;
            case PROVISION_WALLET -> value.state() == CardState.ACTIVE && find(mutation.wallet()) == null && value.wallets().size() < 32;
            case SUSPEND_WALLET -> walletState(mutation.wallet(), "ACTIVE");
            case RESUME_WALLET -> value.state() == CardState.ACTIVE && walletState(mutation.wallet(), "SUSPENDED");
            case REMOVE_WALLET -> find(mutation.wallet()) != null && !walletState(mutation.wallet(), "REMOVED");
        };
        if (!allowed) throw new CardProblem(409, "CARD_ACTION_NOT_ALLOWED");
        if (mutation.limits() != null && mutation.limits().stream().anyMatch(limit -> !limit.currency().equals(value.currency())))
            throw new CardProblem(400, "LIMIT_CURRENCY_MISMATCH");
        value = copy(value.bankCardId(), value.maskedPan(), value.expiry(), value.vaultToken(), value.state(),
                value.controls(), value.limits(), value.wallets(), commandId, now);
    }

    public void finish(UUID commandId, CardMutation mutation, CardCompletion completion, Instant now) {
        requirePending(commandId);
        CardState next = switch (mutation.action()) {
            case ISSUE, REPLACE -> completion.state();
            case ACTIVATE, RESUME -> CardState.ACTIVE;
            case SUSPEND -> CardState.SUSPENDED;
            case CLOSE -> CardState.CLOSED;
            default -> value.state();
        };
        boolean newCard = mutation.action() == CardAction.ISSUE || mutation.action() == CardAction.REPLACE;
        if (newCard && (completion.bankCardId() == null || !completion.bankCardId().matches("[A-Za-z0-9_.:-]{1,128}")
                || completion.maskedPan() == null || !completion.maskedPan().matches("\\*{8,15}[0-9]{4}")
                || completion.expiry() == null || !(next == CardState.ACTIVE || next == CardState.INACTIVE)))
            throw new CardProblem(502, "INVALID_BANK_CARD_DATA");
        if (!newCard && completion.bankCardId() != null && !completion.bankCardId().equals(value.bankCardId()))
            throw new CardProblem(409, "BANK_CARD_REFERENCE_MISMATCH");
        if (!newCard && completion.state() != null && completion.state() != next)
            throw new CardProblem(409, "BANK_CARD_STATE_MISMATCH");
        ArrayList<WalletToken> wallets = new ArrayList<>(value.wallets());
        if (mutation.action() == CardAction.PROVISION_WALLET) {
            if (completion.walletReference() == null || !completion.walletReference().matches("[A-Za-z0-9_.:-]{1,256}"))
                throw new CardProblem(502, "INVALID_WALLET_REFERENCE");
            wallets.add(new WalletToken(mutation.wallet(), completion.walletReference(), "ACTIVE"));
        } else if (mutation.wallet() != null) {
            WalletToken previous = find(mutation.wallet());
            String walletState = switch (mutation.action()) {
                case SUSPEND_WALLET -> "SUSPENDED";
                case RESUME_WALLET -> "ACTIVE";
                case REMOVE_WALLET -> "REMOVED";
                default -> throw new CardProblem(400, "INVALID_WALLET_COMMAND");
            };
            wallets.remove(previous);
            wallets.add(new WalletToken(previous.enrollment(), previous.reference(), walletState));
        }
        if (mutation.action() == CardAction.CLOSE || mutation.action() == CardAction.REPLACE)
            wallets.replaceAll(token -> new WalletToken(token.enrollment(), token.reference(), "REMOVED"));
        value = copy(newCard ? completion.bankCardId() : value.bankCardId(), newCard ? completion.maskedPan() : value.maskedPan(),
                newCard ? completion.expiry() : value.expiry(), newCard ? completion.vaultToken() : value.vaultToken(), next,
                mutation.controls() == null ? value.controls() : mutation.controls(),
                mutation.limits() == null ? value.limits() : mutation.limits(), wallets, null, now);
    }

    public void decline(UUID commandId, CardAction action, Instant now) {
        requirePending(commandId);
        value = copy(value.bankCardId(), value.maskedPan(), value.expiry(), value.vaultToken(),
                action == CardAction.ISSUE ? CardState.DECLINED : value.state(), value.controls(), value.limits(), value.wallets(), null, now);
    }

    private void requirePending(UUID commandId) {
        if (commandId == null || value.pendingCommand() == null || !Objects.equals(value.pendingCommand(), commandId))
            throw new CardProblem(409, "COMMAND_NOT_CURRENT");
    }
    private WalletToken find(WalletEnrollment enrollment) {
        if (enrollment == null) return null;
        return value.wallets().stream().filter(token -> token.enrollment().equals(enrollment) && !token.state().equals("REMOVED"))
                .findFirst().orElse(null);
    }
    private boolean walletState(WalletEnrollment enrollment, String state) {
        WalletToken token = find(enrollment);
        return token != null && token.state().equals(state);
    }
    private CardSnapshot copy(String bankId, String mask, java.time.YearMonth expiry, UUID token, CardState state,
                              CardControls controls, List<CardLimit> limits, List<WalletToken> wallets,
                              UUID pending, Instant now) {
        return new CardSnapshot(value.id(), value.clientId(), value.holderId(), value.accountId(), value.providerCode(),
                value.bankAccountId(), value.currency(), value.productCode(), value.form(), value.holderName(), bankId,
                mask, expiry, token, state, controls, limits, wallets, pending, value.revision() + 1, value.createdAt(), now);
    }
}
