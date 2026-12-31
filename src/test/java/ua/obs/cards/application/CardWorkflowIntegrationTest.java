package ua.obs.cards.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import ua.obs.cards.CardApplication;
import ua.obs.cards.application.access.*;
import ua.obs.cards.application.bank.*;
import ua.obs.cards.application.vault.*;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.card.*;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.infrastructure.access.GrpcBankingAccess;

@org.springframework.test.context.TestPropertySource(properties="obs.audit.relay-enabled=false")
// These settings load no application.properties, so the test profile must be named here.
@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest(classes = CardApplication.class, properties = "spring.config.location=classpath:application-test.yml")
@AutoConfigureMockMvc
@Testcontainers
class CardWorkflowIntegrationTest {
    @Container static final PostgreSQLContainer DATABASE = new PostgreSQLContainer("postgres:18-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DATABASE::getJdbcUrl);
        properties.add("spring.datasource.username", DATABASE::getUsername);
        properties.add("spring.datasource.password", DATABASE::getPassword);
        properties.add("cards.workloads.retention-reviewers", () -> "spiffe://obs.test/reviewer");
        properties.add("cards.workloads.retention-erasers", () -> "spiffe://obs.test/eraser");
    }
    @Autowired CardRegistry registry;
    @Autowired BankCommandLedger ledger;
    @Autowired VaultService vault;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @MockitoBean GrpcBankingAccess dependencies;
    private UUID client;
    private UUID holder;
    private UUID account;
    private AccessIdentity identity;
    private static final String PAN = "4111111111111111";

    @BeforeEach void setup() {
        jdbc.execute("truncate cards.audit_outbox,cards.card_audit,cards.card_command,cards.card,cards.vault_card_audit,cards.vault_card,cards.vault_owner_lock cascade");
        client = id(); holder = id(); account = id();
        identity = new AccessIdentity(id(), id(), id(), client);
        when(dependencies.requireIssuable(eq(client), eq(account), eq("TEST")))
                .thenReturn(new AccountReference(account, "bank-account-1", "UAH"));
        when(dependencies.authenticate("customer-token")).thenReturn(identity);
        when(dependencies.allowed(any(), anyString(), anyString(), anyString())).thenReturn(true);
    }

    @Test void retentionReviewDefaultsToDryRunAndDeliversNoCardDetails() throws Exception {
        UUID token = vault.enroll(client, holder, PAN, YearMonth.of(2035, 12), CardPurpose.DEBIT).token();
        vault.revoke(client, token);
        String path = "/internal/v1/clients/" + client + "/vault-retention";
        java.security.cert.X509Certificate reviewer = mock(java.security.cert.X509Certificate.class);
        java.security.cert.X509Certificate eraser = mock(java.security.cert.X509Certificate.class);
        when(reviewer.getSubjectAlternativeNames()).thenReturn(List.of(List.of(6, "spiffe://obs.test/reviewer")));
        when(eraser.getSubjectAlternativeNames()).thenReturn(List.of(List.of(6, "spiffe://obs.test/eraser")));
        String attribute = "jakarta.servlet.request.X509Certificate";
        String body = mvc.perform(post(path + "/review").servletPath(path + "/review").secure(true)
                .requestAttr(attribute, new java.security.cert.X509Certificate[]{reviewer}))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.erasureEnabled").value(false)).andExpect(jsonPath("$.dueOnPage").value(0))
                .andExpect(jsonPath("$.items[0].token").value(token.toString()))
                .andExpect(jsonPath("$.items[0].reason").value("REVOKED")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain(PAN, holder.toString(), "maskedPan", "expiry", "fingerprint", "encrypted", "keyId");
        String erase = path + "/" + token + "/erase";
        mvc.perform(post(erase).servletPath(erase).secure(true).requestAttr(attribute, new java.security.cert.X509Certificate[]{eraser})
                .contentType("application/json").content("{\"policyId\":\"" + id() + "\",\"expectedVersion\":1}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("VAULT_ERASURE_DISABLED"));
        assertThat(vault.inspect(client, token).maskedPan()).isNotNull();
        assertThat(jdbc.queryForList("SELECT payload FROM cards.audit_outbox WHERE payload::jsonb->>'action'='CARD_VAULT_ERASED'", String.class))
                .singleElement().satisfies(payload -> assertThat(payload).contains("VAULT_ERASURE_DISABLED", "spiffe://obs.test/eraser").doesNotContain(PAN));
    }

    @Test void issuanceOutboxRetryPendingAndCallbackAreAtomicAndDoNotStorePan() {
        AcceptedCommand accepted = order("issue-1");
        assertThat(accepted.card().state()).isEqualTo(CardState.ORDERED);
        assertThat(accepted.command().status()).isEqualTo("QUEUED");
        assertThat(order("issue-1").command().id()).isEqualTo(accepted.command().id());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.audit_outbox WHERE payload::jsonb->>'action'='CARD_ISSUE_REQUESTED'",Long.class)).isEqualTo(1);
        verify(dependencies, times(1)).requireIssuable(client, account, "TEST");
        DispatchTask task = ledger.claim();
        assertThat(task.instruction().commandId()).isEqualTo(accepted.command().id());
        assertThat(task.instruction().controls()).isEqualTo(CardControls.secureDefaults());
        assertThat(ledger.claim()).isNull();
        ledger.retry(task, "BANK_UNAVAILABLE");
        assertThat(registry.progress(client, accepted.card().id(), accepted.command().id()).status()).isEqualTo("RETRY");
        jdbc.update("update cards.card_command set next_attempt=now()-interval '1 second'");
        DispatchTask again = ledger.claim();
        assertThat(again.instruction()).isEqualTo(task.instruction());
        ledger.received(again, receipt(again.instruction().commandId(), "PENDING", null));
        assertThat(registry.inspect(client, accepted.card().id()).state()).isEqualTo(CardState.ORDERED);
        BankReceipt completed = receipt(again.instruction().commandId(), "COMPLETED", bankData(PAN, YearMonth.of(2035, 12)));
        assertThat(ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", completed).status()).isEqualTo("SUCCEEDED");
        assertThat(ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", completed).status()).isEqualTo("SUCCEEDED");
        assertThat(ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", receipt(accepted.command().id(), "PENDING", null)).status())
                .isEqualTo("SUCCEEDED");
        CardSnapshot card = registry.inspect(client, accepted.card().id());
        assertThat(card.state()).isEqualTo(CardState.ACTIVE); assertThat(card.pendingCommand()).isNull();
        assertThat(vault.resolve(client, card.vaultToken()).pan()).isEqualTo(PAN);
        String persisted = jdbc.queryForObject("select snapshot_json from cards.card", String.class)
                + jdbc.queryForObject("select instruction_json||mutation_json from cards.card_command", String.class);
        assertThat(persisted).doesNotContain(PAN).contains("************1111");
        assertThat(jdbc.queryForObject("select count(*) from cards.card_audit where event='SUCCEEDED'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards.audit_outbox WHERE payload::jsonb->>'action'='CARD_ISSUE_SUCCEEDED'",Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT payload FROM cards.audit_outbox",String.class)).allSatisfy(payload -> assertThat(payload).doesNotContain(PAN,"TEST HOLDER","bank-account-1"));
        assertThatThrownBy(() -> ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank",
                new BankReceipt(accepted.command().id(), "request-1", "REJECTED", "DECLINED", null, null)))
                .isInstanceOf(CardProblem.class).hasMessage("BANK_RESULT_CONFLICT");
    }

    @Test void duplicateConcurrentIssuanceCreatesOneCardAndOneCommand() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<AcceptedCommand>> futures = new ArrayList<>();
            for (int index = 0; index < 8; index++) futures.add(executor.submit(() -> order("same-key")));
            List<UUID> ids = new ArrayList<>();
            for (Future<AcceptedCommand> future : futures) ids.add(future.get(20, TimeUnit.SECONDS).command().id());
            assertThat(ids).containsOnly(ids.getFirst());
        }
        assertThat(jdbc.queryForObject("select count(*) from cards.card", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from cards.card_command", Integer.class)).isEqualTo(1);
    }

    @Test void providerOutsidePanAllowlistCanOnlyIssueMaskedCards() {
        when(dependencies.requireIssuable(client, account, "MASKED"))
                .thenReturn(new AccountReference(account, "bank-account-2", "UAH"));
        AcceptedCommand accepted = registry.order(client, "spiffe://obs.test/card-worker", "masked-only",
                new IssuanceDetails(holder, account, "MASKED", "DEBIT", CardForm.VIRTUAL, "TEST HOLDER"));
        UUID id = accepted.command().id();
        BankReceipt raw = receipt(id, "COMPLETED", bankData(PAN, YearMonth.of(2035, 12)));
        assertThatThrownBy(() -> ledger.callback(client, id, "spiffe://obs.test/bank", raw))
                .isInstanceOf(CardProblem.class).hasMessage("UNEXPECTED_BANK_PAN");
        assertThat(registry.progress(client, accepted.card().id(), id).status()).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("select count(*) from cards.vault_card", Integer.class)).isZero();
        assertThat(jdbc.queryForList("select payload from cards.audit_outbox", String.class))
                .allSatisfy(payload -> assertThat(payload).doesNotContain(PAN));
        BankReceipt masked = receipt(id, "COMPLETED", bankData(null, YearMonth.of(2035, 12)));
        assertThat(ledger.callback(client, id, "spiffe://obs.test/bank", masked).status()).isEqualTo("SUCCEEDED");
        assertThat(ledger.callback(client, id, "spiffe://obs.test/bank", masked).status()).isEqualTo("SUCCEEDED");
        CardSnapshot card = registry.inspect(client, accepted.card().id());
        assertThat(card.maskedPan()).isEqualTo("************1111");
        assertThat(card.vaultToken()).isNull();
        assertThat(jdbc.queryForObject("select receipt_fingerprint from cards.card_command where id = ?", String.class, id))
                .startsWith("v2.");
    }

    @Test void simultaneousDifferentChangesAllowOnlyOneAndRejectedChangePreservesBankState() throws Exception {
        CardSnapshot card = activeCard();
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Callable<String> one = () -> attempt(card, "suspend-1");
            Callable<String> two = () -> attempt(card, "suspend-2");
            List<Future<String>> futures = executor.invokeAll(List.of(one, two));
            List<String> results = List.of(futures.get(0).get(), futures.get(1).get());
            assertThat(results).containsExactlyInAnyOrder("ACCEPTED", "REVISION_CONFLICT");
        }
        CardSnapshot pending = registry.inspect(client, card.id());
        assertThat(pending.state()).isEqualTo(CardState.ACTIVE);
        ledger.callback(client, pending.pendingCommand(), "spiffe://obs.test/bank",
                new BankReceipt(pending.pendingCommand(), "suspend-result", "REJECTED", "BANK_POLICY", null, null));
        assertThat(registry.inspect(client, card.id()).state()).isEqualTo(CardState.ACTIVE);
        assertThat(registry.inspect(client, card.id()).pendingCommand()).isNull();
    }

    @Test void replacementWithSamePanNewExpiryRevokesOldTokenAndCloseRevokesNewToken() {
        CardSnapshot card = activeCard();
        UUID oldToken = card.vaultToken();
        AcceptedCommand replacement = registry.requestChange(client, card.id(), "spiffe://obs.test/card-worker", "replace", card.revision(), mutation(CardAction.REPLACE));
        ledger.callback(client, replacement.command().id(), "spiffe://obs.test/bank", receipt(replacement.command().id(), "COMPLETED", bankData(PAN, YearMonth.of(2036, 12))));
        CardSnapshot renewed = registry.inspect(client, card.id());
        assertThat(renewed.vaultToken()).isNotEqualTo(oldToken);
        assertThatThrownBy(() -> vault.resolve(client, oldToken)).isInstanceOf(CardProblem.class).hasMessage("STORED_CARD_REVOKED");
        assertThat(vault.resolve(client, renewed.vaultToken()).expiry()).isEqualTo(YearMonth.of(2036, 12));
        AcceptedCommand closure = registry.requestChange(client, card.id(), "spiffe://obs.test/card-worker", "close", renewed.revision(), mutation(CardAction.CLOSE));
        ledger.callback(client, closure.command().id(), "spiffe://obs.test/bank", receipt(closure.command().id(), "COMPLETED", null));
        assertThat(registry.inspect(client, card.id()).state()).isEqualTo(CardState.CLOSED);
        assertThatThrownBy(() -> vault.resolve(client, renewed.vaultToken())).isInstanceOf(CardProblem.class).hasMessage("STORED_CARD_REVOKED");
    }

    @Test void invalidBankResultRollsBackCardCommandAndVault() {
        AcceptedCommand accepted = order("bad-result");
        BankCardData bad = new BankCardData("bank-card-1", "CLOSED", PAN, "************1111", YearMonth.of(2035, 12));
        assertThatThrownBy(() -> ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", receipt(accepted.command().id(), "COMPLETED", bad)))
                .isInstanceOf(CardProblem.class);
        assertThat(registry.inspect(client, accepted.card().id()).state()).isEqualTo(CardState.ORDERED);
        assertThat(registry.progress(client, accepted.card().id(), accepted.command().id()).status()).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("select count(*) from cards.vault_card", Integer.class)).isZero();
    }

    @Test void clientIsolationAndIdempotencyConflictAreEnforced() {
        AcceptedCommand accepted = order("scope");
        assertThatThrownBy(() -> registry.inspect(id(), accepted.card().id())).hasMessage("CARD_NOT_FOUND");
        assertThatThrownBy(() -> registry.requestChange(client, accepted.card().id(), "spiffe://obs.test/card-worker", "scope", 1, mutation(CardAction.CLOSE)))
                .hasMessage("IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> ledger.callback(id(), accepted.command().id(), "spiffe://obs.test/bank", receipt(accepted.command().id(), "COMPLETED", null)))
                .hasMessage("COMMAND_NOT_FOUND");
    }

    @Test void staleLeasesCannotOverwriteBankCallbackOrClaimedRetry() {
        AcceptedCommand accepted = order("race");
        DispatchTask first = ledger.claim();
        jdbc.update("update cards.card_command set lease_until=now()-interval '1 second'");
        DispatchTask second = ledger.claim();
        ledger.received(first, receipt(accepted.command().id(), "REJECTED", null));
        assertThat(registry.progress(client, accepted.card().id(), accepted.command().id()).status()).isEqualTo("IN_FLIGHT");
        ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", receipt(accepted.command().id(), "COMPLETED", bankData(PAN, YearMonth.of(2035, 12))));
        ledger.retry(second, "late-timeout");
        assertThat(registry.progress(client, accepted.card().id(), accepted.command().id()).status()).isEqualTo("SUCCEEDED");
    }

    @Test void clientHttpStoresOnlySafeMetadataAndRejectsUnknownDuplicateAndOversizedJson() throws Exception {
        String body = "{\"holderId\":\"" + holder + "\",\"pan\":\"" + PAN + "\",\"expiry\":\"2035-12\",\"purpose\":\"BOTH\"}";
        mvc.perform(post("/api/v1/stored-cards").servletPath("/api/v1/stored-cards").header("Authorization", "Bearer customer-token").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.maskedPan").value("************1111")).andExpect(jsonPath("$.pan").doesNotExist());
        mvc.perform(post("/api/v1/stored-cards").servletPath("/api/v1/stored-cards").header("Authorization", "Bearer customer-token").contentType("application/json")
                .content(body.replace("}", ",\"cvv\":\"123\"}"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/stored-cards").servletPath("/api/v1/stored-cards").header("Authorization", "Bearer customer-token").contentType("application/json")
                .content(body.replace("}", ",\"pan\":\"" + PAN + "\"}"))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/stored-cards").servletPath("/api/v1/stored-cards").header("Authorization", "Bearer customer-token").contentType("application/json")
                .content(" ".repeat(131073))).andExpect(status().isPayloadTooLarge());
        mvc.perform(post("/vault/v1/clients/" + client + "/tokens/" + holder + "/resolve").servletPath("/vault/v1/clients/" + client + "/tokens/" + holder + "/resolve").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test void permissionsAreCheckedForCardReadAndListsFilterDeniedCards() throws Exception {
        CardSnapshot card = activeCard();
        doThrow(new CardProblem(403, "ACCESS_DENIED")).when(dependencies).require(identity, "READ", "CARD", card.id().toString());
        mvc.perform(get("/api/v1/cards/" + card.id()).servletPath("/api/v1/cards/" + card.id()).header("Authorization", "Bearer customer-token")).andExpect(status().isForbidden());
        when(dependencies.allowed(identity, "READ", "CARD", card.id().toString())).thenReturn(false);
        mvc.perform(get("/api/v1/cards").servletPath("/api/v1/cards").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.cards").isEmpty());
    }

    @Test void clientHttpIssueMutationAndCommandPollingRespectRevisionAndCompanyContext() throws Exception {
        String body = mapper.writeValueAsString(new IssuanceDetails(holder, account, "TEST", "DEBIT", CardForm.VIRTUAL, "TEST HOLDER"));
        String response = mvc.perform(post("/api/v1/cards/issue").servletPath("/api/v1/cards/issue")
                        .header("Authorization", "Bearer customer-token").header("Idempotency-Key", "http-issue")
                        .contentType("application/json").content(body)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.card.state").value("ORDERED")).andReturn().getResponse().getContentAsString();
        UUID cardId = UUID.fromString(mapper.readTree(response).get("card").get("id").asText());
        UUID commandId = UUID.fromString(mapper.readTree(response).get("command").get("id").asText());
        ledger.callback(client, commandId, "spiffe://obs.test/bank", receipt(commandId, "COMPLETED", bankData(PAN, YearMonth.of(2035, 12))));
        String path = "/api/v1/cards/" + cardId + "/commands";
        mvc.perform(post(path).servletPath(path).header("Authorization", "Bearer customer-token")
                        .header("Idempotency-Key", "http-suspend").contentType("application/json")
                        .content("{\"expectedRevision\":2,\"action\":\"SUSPEND\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.card.state").value("ACTIVE"));
        mvc.perform(post(path).servletPath(path).header("Authorization", "Bearer customer-token")
                        .header("Idempotency-Key", "http-other").contentType("application/json")
                        .content("{\"expectedRevision\":2,\"action\":\"CLOSE\"}"))
                .andExpect(status().isConflict());
        String progressPath = "/api/v1/cards/" + cardId + "/commands/" + commandId;
        mvc.perform(get(progressPath).servletPath(progressPath).header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        verify(dependencies).require(identity, "ISSUE", "CARDS", client.toString());
        verify(dependencies).require(identity, "ISSUE", "ACCOUNT", account.toString());
    }

    private String attempt(CardSnapshot card, String key) {
        try { registry.requestChange(client, card.id(), "spiffe://obs.test/card-worker", key, card.revision(), mutation(CardAction.SUSPEND)); return "ACCEPTED"; }
        catch (CardProblem problem) { return problem.code(); }
    }
    private AcceptedCommand order(String key) {
        return registry.order(client, "spiffe://obs.test/card-worker", key, new IssuanceDetails(holder, account, "TEST", "DEBIT", CardForm.VIRTUAL, "TEST HOLDER"));
    }
    private CardSnapshot activeCard() {
        AcceptedCommand accepted = order("active");
        ledger.callback(client, accepted.command().id(), "spiffe://obs.test/bank", receipt(accepted.command().id(), "COMPLETED", bankData(PAN, YearMonth.of(2035, 12))));
        return registry.inspect(client, accepted.card().id());
    }
    private static CardMutation mutation(CardAction action) { return new CardMutation(action, null, null, null, null); }
    private static BankReceipt receipt(UUID id, String outcome, BankCardData data) {
        return new BankReceipt(id, "request-1", outcome, outcome.equals("REJECTED") ? "BANK_POLICY" : null, data, null);
    }
    private static BankCardData bankData(String pan, YearMonth expiry) { return new BankCardData("bank-card-1", "ACTIVE", pan, "************1111", expiry); }
    private static UUID id() { return Identifiers.next(Instant.now()); }
}
