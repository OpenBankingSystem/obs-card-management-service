package ua.obs.cards.web.security;

import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import ua.obs.tls.DeploymentProfile;

/**
 * Traffic, including probes, terminates mTLS on the cards listener itself. Applies to every deployment that does not
 * declare itself dev, test or local, so a forgotten profile cannot switch the protection off.
 */
final class CardTransportPolicy {
    private CardTransportPolicy() {}

    static void validate(Environment environment) {
        if (!DeploymentProfile.strict(environment)) return;
        Binder binder = Binder.get(environment);
        if (!binder.bind("server.ssl.enabled", Boolean.class).orElse(false)
                || !"NEED".equalsIgnoreCase(binder.bind("server.ssl.client-auth", String.class).orElse(""))
                || !"none".equalsIgnoreCase(binder.bind("server.forward-headers-strategy", String.class).orElse("none")))
            throw new IllegalStateException("Cards require HTTPS, mandatory mTLS and no forwarded identity");
        if (binder.bind("cards.bank.allow-http", Boolean.class).orElse(false))
            throw new IllegalStateException("Cards require HTTPS bank connections");
        requireVerifiedDatabase(binder.bind("spring.datasource.url", String.class).orElse(""));
        binder.bind("spring.datasource.hikari.jdbc-url", String.class).ifBound(CardTransportPolicy::requireVerifiedDatabase);
        binder.bind("spring.flyway.url", String.class).ifBound(CardTransportPolicy::requireVerifiedDatabase);
        Map<String, String> props = binder.bind("spring.datasource.hikari.data-source-properties",
                Bindable.mapOf(String.class, String.class)).orElse(Map.of());
        if (props.keySet().stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith("ssl"))
                || binder.bind("spring.datasource.jndi-name", String.class).isBound()
                || binder.bind("spring.datasource.hikari.data-source-class-name", String.class).isBound())
            throw new IllegalStateException("Configure database TLS in the verified PostgreSQL URL");
    }

    private static void requireVerifiedDatabase(String url) {
        if (!verified(url)) throw new IllegalStateException("Card database requires PostgreSQL sslmode=verify-full");
    }

    private static boolean verified(String url) {
        if (!url.startsWith("jdbc:postgresql://")) return false;
        try {
            URI uri = URI.create(url.substring("jdbc:".length()));
            if (uri.getRawAuthority() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getRawQuery() == null) return false;
            Set<String> keys = new HashSet<>();
            for (String option : uri.getRawQuery().split("&", -1)) {
                int split = option.indexOf('=');
                if (split <= 0) return false;
                String key = option.substring(0, split);
                if (!key.matches("[A-Za-z][A-Za-z0-9_.-]*") || !keys.add(key.toLowerCase(Locale.ROOT))) return false;
                if ("sslmode".equals(key)) {
                    if (!"verify-full".equals(option.substring(split + 1))) return false;
                } else if (key.toLowerCase(Locale.ROOT).startsWith("ssl")
                        && !Set.of("sslrootcert", "sslcert", "sslkey").contains(key)) return false;
            }
            return keys.contains("sslmode");
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }
}
