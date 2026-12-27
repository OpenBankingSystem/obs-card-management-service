package ua.obs.cards.application.bank;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import ua.obs.cards.domain.CardProblem;

/** Raw PAN ingress is opt-in for each isolated card deployment and issuing provider. */
@ConfigurationProperties("cards.pan")
public record PanPolicy(boolean customerEnrollment, Set<String> issuerProviders) {
    public PanPolicy {
        issuerProviders = issuerProviders == null ? Set.of() : Set.copyOf(issuerProviders);
        if (issuerProviders.stream().anyMatch(code -> !code.matches("[A-Z0-9_-]{1,32}"))) {
            throw new IllegalArgumentException("PAN ingress requires exact issuer provider codes");
        }
    }

    public void requireIssuer(String providerCode) {
        if (providerCode == null || !issuerProviders.contains(providerCode)) {
            throw new CardProblem(502, "UNEXPECTED_BANK_PAN");
        }
    }
}
