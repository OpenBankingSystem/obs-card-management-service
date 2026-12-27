package ua.obs.cards.web;

import java.util.List;
import ua.obs.cards.application.*;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.card.*;

public final class CardCommands {
    private CardCommands() { }
    public record Change(long expectedRevision, CardAction action, String reason, CardControls controls,
                         List<CardLimit> limits, WalletEnrollment wallet) {
        public Change { if (expectedRevision < 0) throw new CardProblem(400, "INVALID_REVISION"); }
        public CardMutation mutation() { return new CardMutation(action, reason, controls, limits, wallet); }
    }
    public record Accepted(CardView card, CommandView command) {
        public static Accepted from(AcceptedCommand value) { return new Accepted(CardView.from(value.card()), value.command()); }
    }
    public record Page(List<CardView> cards, String nextPageToken) {
        public static Page from(CardPage page) { return new Page(page.cards().stream().map(CardView::from).toList(), page.nextPageToken()); }
    }
}
