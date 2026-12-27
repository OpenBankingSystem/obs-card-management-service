package ua.obs.cards.infrastructure.bank;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;
import ua.obs.cards.application.bank.BankGateway;
import ua.obs.cards.application.bank.PanPolicy;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BankClientProperties.class)
public class BankClientConfiguration {
    @Bean
    BankGateway bankGateway(
            BankClientProperties properties,
            ObjectMapper objectMapper,
            ObjectProvider<SslBundles> sslBundles, PanPolicy panPolicy) {
        return new HttpBankGateway(properties, objectMapper, sslBundles.getIfAvailable(), panPolicy);
    }
}
