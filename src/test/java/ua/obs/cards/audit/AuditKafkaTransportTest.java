package ua.obs.cards.audit;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.mock.env.MockEnvironment;

class AuditKafkaTransportTest {
    private final AuditConfiguration audit = new AuditConfiguration();

    @Test void validatesTheFinalProducerSettingsIncludingOverrides() {
        for (String[] profiles : List.of(new String[] {"dev", "prod"}, new String[] {"production"}, new String[] {}, new String[] {"prdo"})) {
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles(profiles);
            KafkaProperties properties = new KafkaProperties();
            assertThatThrownBy(() -> audit.auditKafkaProducerFactory(properties, environment, 10000))
                    .isInstanceOf(IllegalStateException.class);
            properties.getProperties().put("security.protocol", "SSL");
            properties.getProperties().put("ssl.endpoint.identification.algorithm", "https");
            Map<String, String> producer = properties.getProducer().getProperties();
            for (String protocol : Set.of("SSL", "SASL_SSL")) {
                producer.put("security.protocol", protocol);
                assertThat(audit.auditKafkaProducerFactory(properties, environment, 10000).getConfigurationProperties())
                        .containsEntry("security.protocol", protocol)
                        .containsEntry("ssl.endpoint.identification.algorithm", "https");
            }
            for (String protocol : Set.of("SASL_PLAINTEXT", "PLAINTEXT")) {
                producer.put("security.protocol", protocol);
                assertThatThrownBy(() -> audit.auditKafkaProducerFactory(properties, environment, 10000))
                        .isInstanceOf(IllegalStateException.class);
            }
            producer.remove("security.protocol");
            producer.put("ssl.endpoint.identification.algorithm", "");
            assertThatThrownBy(() -> audit.auditKafkaProducerFactory(properties, environment, 10000))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test void localDevelopmentKeepsItsBrokerSettings() {
        KafkaProperties properties = new KafkaProperties();
        properties.getProperties().put("security.protocol", "PLAINTEXT");
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        assertThat(audit.auditKafkaProducerFactory(properties, dev, 10000).getConfigurationProperties())
                .containsEntry("security.protocol", "PLAINTEXT");
    }
}
