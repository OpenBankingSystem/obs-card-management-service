package ua.obs.cards.domain.card;

import java.util.HashSet;
import java.util.List;
import ua.obs.cards.domain.CardProblem;

public record CardMutation(CardAction action, String reason, CardControls controls,
                           List<CardLimit> limits, WalletEnrollment wallet) {
    public CardMutation {
        if (action == null || reason != null && (reason.isBlank() || reason.length() > 128 || reason.chars().anyMatch(Character::isISOControl)))
            throw new CardProblem(400, "INVALID_CARD_COMMAND");
        boolean walletAction = action.name().endsWith("WALLET");
        if ((controls != null) != (action == CardAction.UPDATE_CONTROLS)
                || (limits != null) != (action == CardAction.UPDATE_LIMITS) || (wallet != null) != walletAction)
            throw new CardProblem(400, "INVALID_COMMAND_PAYLOAD");
        if (limits != null) {
            HashSet<String> keys = new HashSet<>();
            if (limits.size() > 32 || limits.stream().anyMatch(limit -> limit == null || !keys.add(limit.key())))
                throw new CardProblem(400, "DUPLICATE_OR_INVALID_LIMIT");
            limits = List.copyOf(limits);
        }
    }
    public static CardMutation issuance() { return new CardMutation(CardAction.ISSUE, null, null, null, null); }
}
