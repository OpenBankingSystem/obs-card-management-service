package ua.obs.cards.application.access;

import java.util.UUID;

public interface AccountDirectory {
    AccountReference requireIssuable(UUID clientId, UUID accountId, String providerCode);
}
