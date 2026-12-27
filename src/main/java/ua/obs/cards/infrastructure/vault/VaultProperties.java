package ua.obs.cards.infrastructure.vault;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cards.vault")
public record VaultProperties(Map<String, String> encryptionKeys, String activeKeyId, String fingerprintKey) {
    public VaultProperties {
        encryptionKeys = encryptionKeys == null ? Map.of() : Map.copyOf(encryptionKeys);
    }

    @Override
    public String toString() {
        return "VaultProperties[keys=REDACTED]";
    }
}
