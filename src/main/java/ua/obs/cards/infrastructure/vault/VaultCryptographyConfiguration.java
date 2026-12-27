package ua.obs.cards.infrastructure.vault;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ua.obs.cards.application.vault.VaultCipher;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(VaultProperties.class)
public class VaultCryptographyConfiguration {
    @Bean
    VaultCipher vaultCipher(VaultProperties properties) {
        return new AesGcmVaultCipher(properties);
    }
}
