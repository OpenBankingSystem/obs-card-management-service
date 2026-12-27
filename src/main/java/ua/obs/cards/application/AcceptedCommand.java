package ua.obs.cards.application;
import ua.obs.cards.domain.card.CardSnapshot;
public record AcceptedCommand(CardSnapshot card, CommandView command) { }
