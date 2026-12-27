package ua.obs.cards.infrastructure.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ua.obs.cards.application.vault.SafeStoredCard;
import ua.obs.cards.application.vault.VaultCipher;
import ua.obs.cards.application.vault.VaultService;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.CardState;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes = VaultJpaIntegrationTest.PersistenceConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.config.name=vault-integration", "spring.main.banner-mode=off"})
class VaultJpaIntegrationTest {
    private static final String PAN = "4111111111111111";
    private static final YearMonth EXPIRY = YearMonth.of(2029, 12);
    @Container
    static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    @Autowired
    private VaultService service;
    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.open-in-view", () -> "false");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.flyway.schemas", () -> "cards");
        registry.add("spring.flyway.default-schema", () -> "cards");
    }

    @Test
    void concurrentDuplicateEnrollmentsCommitOneTokenAndAuditEveryCaller() throws Exception {
        UUID clientId = UUID.randomUUID();
        UUID holderId = UUID.randomUUID();
        int parallelRequests = 8;
        CountDownLatch ready = new CountDownLatch(parallelRequests);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SafeStoredCard>> futures = new ArrayList<>();
        List<SafeStoredCard> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int request = 0; request < parallelRequests; request++) {
                String actor = "spiffe://obs.test/request-" + request;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(20, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent test did not start");
                    }
                    return service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH, actor);
                }));
            }
            assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<SafeStoredCard> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
        }
        assertThat(results).extracting(SafeStoredCard::token).containsOnly(results.getFirst().token());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.audit_outbox WHERE partition_key=?",Long.class,clientId.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card WHERE client_id = ?",
                Integer.class, clientId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE client_id = ?",
                Integer.class, clientId)).isEqualTo(parallelRequests);
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT actor) FROM cards.vault_card_audit WHERE client_id = ?",
                Integer.class, clientId)).isEqualTo(parallelRequests);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE client_id = ? AND action = 'TOKENIZED'",
                Integer.class, clientId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT row_to_json(card)::text FROM cards.vault_card card WHERE client_id = ?",
                String.class, clientId)).doesNotContain(PAN);
        assertThat(service.resolve(clientId, results.getFirst().token(), "spiffe://obs.test/bank").pan()).isEqualTo(PAN);
    }

    @Test
    void renewalCommitsRevocationAndReplacementAsOneTransaction() {
        UUID clientId = UUID.randomUUID();
        UUID holderId = UUID.randomUUID();
        SafeStoredCard original = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH, "spiffe://obs.test/owner");
        service.confirm(clientId, original.token(), "spiffe://obs.test/bank");

        SafeStoredCard replacement = service.renew(clientId, original.token(), PAN, EXPIRY.plusYears(2),
                CardPurpose.BOTH, "spiffe://obs.test/bank");
        service.confirm(clientId, replacement.token(), "spiffe://obs.test/bank");
        assertThat(replacement.token()).isNotEqualTo(original.token());
        assertThat(service.inspect(clientId, original.token()).state()).isEqualTo(CardState.REVOKED);
        assertThat(service.inspect(clientId, replacement.token()).state()).isEqualTo(CardState.CONFIRMED);
        assertThatThrownBy(() -> service.resolve(clientId, original.token(), "spiffe://obs.test/bank"))
                .hasMessage("STORED_CARD_REVOKED");
        assertThat(service.resolve(clientId, replacement.token(), "spiffe://obs.test/bank").expiry()).isEqualTo(EXPIRY.plusYears(2));
        Map<String, Object> event = jdbc.queryForMap("""
                SELECT actor, related_token FROM cards.vault_card_audit
                WHERE client_id = ? AND token = ? AND action = 'RENEWED'
                """, clientId, replacement.token());
        assertThat(event.get("actor")).isEqualTo("spiffe://obs.test/bank");
        assertThat(event.get("related_token")).isEqualTo(original.token());
    }

    @Test
    void failedRenewalLeavesThePreviousTokenActiveAndDoesNotCommitPartialAudit() {
        UUID clientId = UUID.randomUUID();
        UUID holderId = UUID.randomUUID();
        SafeStoredCard original = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);
        String anotherPan = "5555555555554444";
        service.enroll(clientId, holderId, anotherPan, EXPIRY, CardPurpose.BOTH);
        Long beforeCentral = jdbc.queryForObject("SELECT count(*) FROM cards.audit_outbox WHERE partition_key=?",Long.class,clientId.toString());
        Integer beforeEvents = jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE client_id = ?",
                Integer.class, clientId);

        assertThatThrownBy(() -> service.renew(clientId, original.token(), anotherPan, EXPIRY.plusYears(2),
                CardPurpose.BOTH, "spiffe://obs.test/bank")).hasMessage("STORED_CARD_DETAILS_CONFLICT");

        assertThat(service.inspect(clientId, original.token()).state()).isEqualTo(CardState.REGISTERED);
        // The atomic partial renewal events roll back; only the independent failed attempt remains.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.audit_outbox WHERE partition_key=?",Long.class,clientId.toString())).isEqualTo(beforeCentral+1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE client_id = ?",
                Integer.class, clientId)).isEqualTo(beforeEvents);
        assertThat(service.resolve(clientId, original.token()).pan()).isEqualTo(PAN);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = StoredCardEntity.class)
    @EnableJpaRepositories(basePackageClasses = StoredCardJpaRepository.class)
    @Import({JpaVaultRepository.class, JpaVaultAudit.class, VaultService.class,ua.obs.cards.audit.ServiceAudit.class,ua.obs.cards.audit.AuditTrail.class,ua.obs.cards.audit.AuditEventFactory.class,ua.obs.cards.audit.AuditAttemptAspect.class})
    static class PersistenceConfiguration {
        @Bean ua.obs.messaging.AuditOutboxStore auditOutboxStore(javax.sql.DataSource dataSource,
                org.springframework.transaction.PlatformTransactionManager manager) {
            return new ua.obs.messaging.AuditOutboxStore(dataSource, manager, "cards");
        }
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        VaultCipher vaultCipher() {
            return new AesGcmVaultCipher(AesGcmVaultCipherTest.properties("first"));
        }
    }
}
