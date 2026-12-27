package ua.obs.cards.application;
import java.util.List;
import ua.obs.cards.domain.card.CardSnapshot;
public record CardPage(List<CardSnapshot> cards, String nextPageToken) { }
