package ua.obs.cards.web.security;

import java.net.URI;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("cards.workloads")
public record WorkloadProperties(Set<String> readers, Set<String> writers,
                                 Set<String> bankCallbacks, Set<String> tokenizers, Set<String> detokenizers) {
    public WorkloadProperties {
        readers = identities(readers);
        writers = identities(writers);
        bankCallbacks = identities(bankCallbacks);
        tokenizers = identities(tokenizers);
        detokenizers = identities(detokenizers);
    }

    private static Set<String> identities(Set<String> values) {
        Set<String> result = values == null ? Set.of() : Set.copyOf(values);
        for (String value : result) {
            if (!validIdentity(value)) {
                throw new IllegalArgumentException("Workloads must be exact SPIFFE URI identities");
            }
        }
        return result;
    }

    static boolean validIdentity(String value) {
        if (value == null || value.length() > 255) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            return "spiffe".equals(uri.getScheme()) && uri.getHost() != null && uri.getPort() == -1
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null
                    && uri.getPath() != null && uri.getPath().startsWith("/") && uri.getPath().length() > 1;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}
