package ua.obs.cards.infrastructure.access;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("cards.dependencies")
public record DependencyProperties(String auth, String access, String accounts, String certificate,
                                   String privateKey, String ca) {
    public boolean configured() {
        return present(auth) || present(access) || present(accounts) || present(certificate)
                || present(privateKey) || present(ca);
    }

    public void validate() {
        if (configured() && (!present(auth) || !present(access) || !present(accounts)
                || !present(certificate) || !present(privateKey) || !present(ca))) {
            throw new IllegalArgumentException("Configure Auth, Access, Accounts and dependency mTLS material together");
        }
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
