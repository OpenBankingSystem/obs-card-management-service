package ua.obs.cards.application.access;

import java.util.UUID;

/** Verified bank account reference; account ownership stays with the account service. */
public record AccountReference(UUID accountId, String bankAccountId, String currencyCode) {
}
