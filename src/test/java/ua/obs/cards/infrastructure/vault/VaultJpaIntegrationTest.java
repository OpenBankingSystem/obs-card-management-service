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
import ua.obs.cards.application.vault.VaultRetentionPolicy;
import ua.obs.cards.application.vault.VaultRetentionService;
import ua.obs.cards.application.vault.VaultRetentionService.Approval;
import ua.obs.cards.application.vault.VaultRetentionService.Report;
import ua.obs.cards.application.vault.VaultService;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.CardState;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
@SpringBootTest(classes = VaultJpaIntegrationTest.PersistenceConfiguration.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"spring.config.name=vault-integration", "spring.main.banner-mode=off"})
class VaultJpaIntegrationTest {
    private static final UUID POLICY = UUID.randomUUID();
    private static final String REVIEWER = "spiffe://obs.test/reviewer";
    private static final String ERASER = "spiffe://obs.test/eraser";
    @Autowired private VaultRetentionService retention;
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
        assertThatThrownBy(() -> service.resolve(clientId, results.getFirst().token(), "spiffe://obs.test/bank"))
                .hasMessage("STORED_CARD_NOT_CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE client_id = ? AND action = 'RESOLVED'",
                Integer.class, clientId)).isZero();
        service.confirm(clientId, results.getFirst().token(), "spiffe://obs.test/bank");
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
        assertThatThrownBy(() -> service.resolve(clientId, original.token())).hasMessage("STORED_CARD_NOT_CONFIRMED");
        service.confirm(clientId, original.token());
        assertThat(service.resolve(clientId, original.token()).pan()).isEqualTo(PAN);
    }

    @Test
    void erasureIsScopedAndIdempotentAndPreservesOnlyAnUnusableAuditedTombstone() throws Exception {
        UUID client = UUID.randomUUID();
        UUID holder = UUID.randomUUID();
        UUID token = service.enroll(client, holder, PAN, EXPIRY, CardPurpose.BOTH).token();
        assertThat(retention.review(client, null, REVIEWER).items()).isEmpty();
        assertThatThrownBy(() -> retention.erase(client, token, new Approval(POLICY, 0L), ERASER))
                .hasMessage("VAULT_RETENTION_NOT_DUE");
        service.revoke(client, token);
        Report review = retention.review(client, null, REVIEWER);
        assertThat(review.dueOnPage()).isEqualTo(1);
        assertThat(review.items()).singleElement().satisfies(item -> {
            assertThat(item.token()).isEqualTo(token);
            assertThat(item.reason()).isEqualTo("REVOKED");
        });
        long version = review.items().getFirst().version();
        Approval approved = new Approval(POLICY, version);
        UUID otherClient = UUID.randomUUID();
        assertThat(retention.review(otherClient, null, REVIEWER).items()).isEmpty();
        assertThatThrownBy(() -> retention.erase(otherClient, token, approved, ERASER)).hasMessage("STORED_CARD_NOT_FOUND");
        assertThatThrownBy(() -> retention.erase(client, token, new Approval(UUID.randomUUID(), version), ERASER))
                .hasMessage("VAULT_POLICY_CHANGED");
        assertThatThrownBy(() -> retention.erase(client, token, new Approval(POLICY, version - 1), ERASER))
                .hasMessage("VAULT_REVIEW_STALE");
        assertThatThrownBy(() -> retention.erase(client, token, new Approval(POLICY, null), ERASER))
                .hasMessage("INVALID_ERASURE_APPROVAL");
        assertThat(service.inspect(client, token).maskedPan()).isNotNull();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> first = workers.submit(() -> retention.erase(client, token, approved, ERASER));
            Future<?> second = workers.submit(() -> retention.erase(client, token, approved, ERASER));
            first.get(15, TimeUnit.SECONDS);
            second.get(15, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM cards.vault_card WHERE token=? AND erased_at IS NOT NULL AND erasure_policy_id=?
                AND erasure_reason='REVOKED' AND state='REVOKED' AND version=?
                AND pan_fingerprint IS NULL AND expiry_month IS NULL AND masked_pan IS NULL
                AND encryption_key_id IS NULL AND encryption_nonce IS NULL AND encrypted_card_data IS NULL
                """, Integer.class, token, POLICY, version+1)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT actor FROM cards.vault_card_audit WHERE token=? AND action='ERASED'",
                String.class, token)).containsExactly(ERASER);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE token=?", Integer.class, token))
                .isEqualTo(3);
        assertThat(jdbc.queryForList("""
                SELECT payload FROM cards.audit_outbox WHERE partition_key=? AND payload::jsonb->>'action'='CARD_VAULT_ERASED'
                AND payload::jsonb->>'outcome'='AUDIT_OUTCOME_SUCCESS'
                """, String.class, client.toString())).singleElement().satisfies(payload ->
                        assertThat(payload).contains(ERASER, token.toString()).doesNotContain(PAN, "************1111"));
        assertThat(retention.review(client, null, REVIEWER).items()).isEmpty();
        assertThat(service.inspect(client, token).maskedPan()).isNull();
        assertThat(service.browse(client, holder, 100, 0).getFirst().expiry()).isNull();
        assertThat(service.revoke(client, token).state()).isEqualTo(CardState.REVOKED);
        assertThatThrownBy(() -> service.resolve(client, token)).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> service.rotate(client, token)).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> service.confirm(client, token)).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> jdbc.update("UPDATE cards.vault_card SET updated_at=now() WHERE token=?", token))
                .hasMessageContaining("ERASED_VAULT_CARD_READ_ONLY");
        assertThat(service.enroll(client, holder, PAN, EXPIRY, CardPurpose.BOTH).token()).isNotEqualTo(token);
    }

    @Test
    void reviewPaginatesByStableTokenAndCountsDueItemsOnEachPage() {
        UUID client = UUID.randomUUID();
        UUID token = service.enroll(client, UUID.randomUUID(), PAN, EXPIRY, CardPurpose.BOTH).token();
        service.revoke(client, token);
        jdbc.update("""
                INSERT INTO cards.vault_card (token, client_id, holder_id, pan_fingerprint, masked_pan, expiry_month, purpose,
                    state, encryption_key_id, encryption_nonce, encrypted_card_data, created_at, revoked_at, updated_at)
                SELECT gen_random_uuid(), client_id, holder_id, pan_fingerprint, masked_pan, expiry_month, purpose,
                    state, encryption_key_id, encryption_nonce, encrypted_card_data, created_at, revoked_at, updated_at
                FROM cards.vault_card CROSS JOIN generate_series(1,100) WHERE token=?
                """, token);
        Report first = retention.review(client, null, REVIEWER);
        assertThat(first.items()).hasSize(100);
        assertThat(first.dueOnPage()).isEqualTo(100);
        assertThat(first.nextAfter()).isEqualTo(first.items().getLast().token());
        Report second = retention.review(client, first.nextAfter(), REVIEWER);
        assertThat(second.items()).hasSize(1);
        assertThat(second.dueOnPage()).isEqualTo(1);
        assertThat(first.items()).extracting(VaultRetentionPolicy.Item::token).doesNotContain(second.items().getFirst().token());
        assertThat(second.nextAfter()).isNull();
    }

    @Test
    void expiredDebitCanBeErasedWhileCreditOnlyRemainsUsable() {
        UUID client = UUID.randomUUID();
        UUID debit = service.enroll(client, UUID.randomUUID(), PAN, EXPIRY, CardPurpose.DEBIT).token();
        UUID credit = service.enroll(client, UUID.randomUUID(), PAN, YearMonth.of(2026, 9), CardPurpose.CREDIT).token();
        service.confirm(client, credit);
        jdbc.update("UPDATE cards.vault_card SET expiry_month='2026-09' WHERE token=?", debit);
        Report report = retention.review(client, null, REVIEWER);
        assertThat(report.dueOnPage()).isEqualTo(1);
        assertThat(report.items()).extracting(VaultRetentionPolicy.Item::reason)
                .containsExactlyInAnyOrder("EXPIRED", "EXPIRED_CREDIT");
        assertThatThrownBy(() -> retention.erase(client, credit, new Approval(POLICY, 1L), ERASER))
                .hasMessage("VAULT_RETENTION_NOT_DUE");
        retention.erase(client, debit, new Approval(POLICY, 0L), ERASER);
        assertThat(service.inspect(client, debit).state()).isEqualTo(CardState.REVOKED);
        assertThat(service.resolve(client, credit).pan()).isEqualTo(PAN);
    }

    @Test
    void auditOutageRollsBackErasureAndLeavesNoMisleadingLocalRecord() {
        UUID client = UUID.randomUUID();
        UUID token = service.enroll(client, UUID.randomUUID(), PAN, EXPIRY, CardPurpose.BOTH).token();
        service.revoke(client, token);
        Approval approval = new Approval(POLICY, retention.review(client, null, REVIEWER).items().getFirst().version());
        jdbc.execute("""
                ALTER TABLE cards.audit_outbox ADD CONSTRAINT test_block_erasure_success CHECK
                (payload::jsonb->>'action'<>'CARD_VAULT_ERASED' OR payload::jsonb->>'outcome'<>'AUDIT_OUTCOME_SUCCESS') NOT VALID
                """);
        try {
            assertThatThrownBy(() -> retention.erase(client, token, approval, ERASER)).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("ALTER TABLE cards.audit_outbox DROP CONSTRAINT test_block_erasure_success");
        }
        assertThat(jdbc.queryForObject("SELECT encrypted_card_data IS NOT NULL AND erased_at IS NULL FROM cards.vault_card WHERE token=?",
                Boolean.class, token)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.vault_card_audit WHERE token=? AND action='ERASED'",
                Integer.class, token)).isZero();
        retention.erase(client, token, approval, ERASER);
        assertThat(service.inspect(client, token).maskedPan()).isNull();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = StoredCardEntity.class)
    @EnableJpaRepositories(basePackageClasses = StoredCardJpaRepository.class)
    @Import({JpaVaultRepository.class, JpaVaultAudit.class, VaultService.class, JdbcVaultRetentionStore.class,
            VaultRetentionService.class, ua.obs.cards.audit.ServiceAudit.class,ua.obs.cards.audit.AuditTrail.class,ua.obs.cards.audit.AuditEventFactory.class,ua.obs.cards.audit.AuditAttemptAspect.class})
    static class PersistenceConfiguration {
        @Bean VaultRetentionPolicy retentionPolicy() { return new VaultRetentionPolicy(POLICY, true, 0, 0); }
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
