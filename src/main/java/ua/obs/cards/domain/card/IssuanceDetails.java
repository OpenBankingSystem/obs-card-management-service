package ua.obs.cards.domain.card;

import java.util.UUID;
import ua.obs.cards.domain.CardProblem;

public record IssuanceDetails(UUID holderId, UUID accountId, String providerCode, String productCode,
                              CardForm form, String holderName) {
    public IssuanceDetails {
        if (holderId == null || accountId == null || providerCode == null || !providerCode.matches("[A-Z0-9_-]{1,32}")
                || productCode == null || !productCode.matches("[A-Za-z0-9_.-]{1,64}") || form == null
                || holderName == null || !holderName.matches("[A-Z][A-Z .'-]{0,25}"))
            throw new CardProblem(400, "INVALID_ISSUANCE_DETAILS");
    }
}
