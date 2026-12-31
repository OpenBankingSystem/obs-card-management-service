package ua.obs.cards.infrastructure.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import ua.obs.cards.application.bank.BankCardData;
import ua.obs.cards.application.bank.BankInstruction;
import ua.obs.cards.application.bank.BankReceipt;
import ua.obs.cards.application.bank.PanPolicy;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.card.CardControls;
import ua.obs.cards.domain.card.CardLimit;

class HttpBankGatewayTest {
    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final UUID commandId = UUID.randomUUID();
    private final UUID cardId = UUID.randomUUID();
    private final UUID clientId = UUID.randomUUID();
    private final UUID holderId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final ConcurrentLinkedQueue<ObservedRequest> observed = new ConcurrentLinkedQueue<>();
    private final AtomicReference<HttpHandler> handler = new AtomicReference<>();
    private HttpServer server;
    private ExecutorService executor;
    private BankClientProperties properties;
    private BankClientProperties.Provider provider;
    private HttpBankGateway gateway;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            observed.add(new ObservedRequest(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    exchange.getRequestHeaders().getFirst("X-Correlation-Id"),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            handler.get().handle(exchange);
        });
        server.start();
        properties = new BankClientProperties();
        properties.setAllowHttp(true);
        properties.setRequestTimeout(Duration.ofSeconds(2));
        provider = new BankClientProperties.Provider();
        provider.setBaseUrl(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
        provider.setBearerToken("test-credential");
        properties.setProviders(Map.of("TEST-BANK", provider));
        gateway = new HttpBankGateway(properties, mapper, null, new PanPolicy(false, null));
        handler.set(exchange -> respond(exchange, 202, pendingReceipt()));
    }

    @AfterEach
    void tearDown() {
        gateway.close();
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void stableIdempotencySurvivesRetryAndPolling() {
        AtomicInteger attempts = new AtomicInteger();
        handler.set(exchange -> {
            if (attempts.getAndIncrement() == 0) {
                respondBytes(exchange, 503, "temporarily unavailable".getBytes(StandardCharsets.UTF_8));
            } else {
                respond(exchange, 202, pendingReceipt());
            }
        });
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_UNAVAILABLE");
        assertThat(gateway.submit(instruction()).outcome()).isEqualTo("PENDING");
        assertThat(gateway.inquire("TEST-BANK", commandId).commandId()).isEqualTo(commandId);
        assertThat(observed).hasSize(3).allSatisfy(request -> {
            assertThat(request.idempotencyKey()).isEqualTo(commandId.toString());
            assertThat(request.correlationId()).isEqualTo(commandId.toString());
            assertThat(request.authorization()).isEqualTo("Bearer test-credential");
        });
        List<ObservedRequest> requests = List.copyOf(observed);
        assertThat(requests.get(0).method()).isEqualTo("POST");
        assertThat(requests.get(1).path()).isEqualTo("/v1/card-commands");
        assertThat(requests.get(1).body()).isEqualTo(requests.get(0).body());
        assertThat(requests.get(2).method()).isEqualTo("GET");
        assertThat(requests.get(2).path()).isEqualTo("/v1/card-commands/" + commandId);
        JsonNode body = mapper.readTree(requests.getFirst().body());
        assertThat(body.get("commandId").asText()).isEqualTo(commandId.toString());
        assertThat(body.has("pan")).isFalse();
        assertThat(body.get("controls").get("verificationRequired").asBoolean()).isTrue();
    }

    @Test
    void maskedReceiptsRemainAvailableByDefault() {
        BankCardData card = new BankCardData("bank-card-1", "ACTIVE", null, "************1111", YearMonth.of(2030, 12));
        handler.set(exchange -> respond(exchange, 200, new BankReceipt(commandId, "request-1", "COMPLETED", null, card, null)));
        assertThat(gateway.submit(instruction()).card()).isEqualTo(card);
    }

    @Test
    void completedCardDataUsesYearMonthAndRedactsStringRepresentations() {
        BankCardData card = new BankCardData("bank-card-1", "ACTIVE", "4111111111111111",
                "4111********1111", YearMonth.of(2030, 12));
        BankReceipt receipt = new BankReceipt(commandId, "request-1", "COMPLETED", null, card, null);
        handler.set(exchange -> respond(exchange, 200, receipt));
        assertProblem(() -> gateway.submit(instruction()), 502, "UNEXPECTED_BANK_PAN");
        assertProblem(() -> gateway.inquire("TEST-BANK", commandId), 502, "UNEXPECTED_BANK_PAN");
        gateway.close();
        gateway = new HttpBankGateway(properties, mapper, null, new PanPolicy(false, Set.of("TEST-BANK")));
        BankReceipt result = gateway.submit(instruction());
        assertThat(result.card().pan()).isEqualTo("4111111111111111");
        assertThat(result.card().expiry()).isEqualTo(YearMonth.of(2030, 12));
        assertThat(result.toString()).doesNotContain("4111111111111111", "4111********1111", "bank-card-1");
        assertThat(result.card().toString()).isEqualTo("BankCardData[REDACTED]");
        assertThat(instruction().toString()).doesNotContain("PERSON NAME", "bank-account-1");
        assertThat(provider.toString()).doesNotContain("test-credential");
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "COMPLETED"})
    void duplicatePostRecoversCommittedBankResultUsingOneInquiry(String outcome) {
        BankReceipt receipt = new BankReceipt(commandId, "committed-request", outcome, null, null, null);
        handler.set(exchange -> {
            if (exchange.getRequestMethod().equals("POST")) {
                respondBytes(exchange, 409, "command already committed".getBytes(StandardCharsets.UTF_8));
            } else {
                respond(exchange, 200, receipt);
            }
        });
        assertThat(gateway.submit(instruction())).isEqualTo(receipt);
        assertThat(observed).hasSize(2).allSatisfy(request -> {
            assertThat(request.idempotencyKey()).isEqualTo(commandId.toString());
            assertThat(request.correlationId()).isEqualTo(commandId.toString());
        });
        List<ObservedRequest> requests = List.copyOf(observed);
        assertThat(requests.getFirst().method()).isEqualTo("POST");
        assertThat(requests.getLast().method()).isEqualTo("GET");
        assertThat(requests.getLast().path()).isEqualTo("/v1/card-commands/" + commandId);
    }

    @Test
    void conflictOnInquiryDoesNotStartAnotherInquiryOrPost() {
        handler.set(exchange -> respondBytes(exchange, 409, new byte[0]));
        assertProblem(() -> gateway.inquire("TEST-BANK", commandId), 503, "BANK_UNAVAILABLE");
        assertThat(observed).hasSize(1);
    }

    @Test
    void mismatchedCommandIdCannotBecomeAReceiptForAnotherCommand() {
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(UUID.randomUUID(), "request-1", "COMPLETED", null, null, null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
        handler.set(exchange -> respond(exchange, 422,
                new BankReceipt(UUID.randomUUID(), "request-1", "REJECTED", "PRODUCT_UNAVAILABLE", null, null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
    }

    @Test
    void malformedOrOverlongReferencesCannotPassReceiptValidation() {
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(commandId, "x".repeat(129), "COMPLETED", null, null, null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(commandId, "request-1", "UNKNOWN", null, null, null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"reference with spaces", "reference/with/slash", "reference-é", "reference\ncontrol"})
    void bankRequestWalletAndCardReferencesUseOnlyOpaqueAsciiIds(String invalidReference) {
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(commandId, invalidReference, "COMPLETED", null, null, null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(commandId, "request-1", "COMPLETED", null, null, invalidReference)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
        handler.set(exchange -> respond(exchange, 200,
                new BankReceipt(commandId, "request-1", "COMPLETED", null,
                        new BankCardData(invalidReference, "ACTIVE", null, "************1111", YearMonth.of(2030, 12)), null)));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
    }

    @Test
    void rejectedBankResponseUsesOnlySanitizedCode() {
        handler.set(exchange -> respond(exchange, 422,
                new BankReceipt(commandId, "request-1", "REJECTED", "secret PAN 4111111111111111", null, null)));
        BankReceipt receipt = gateway.submit(instruction());
        assertThat(receipt.outcome()).isEqualTo("REJECTED");
        assertThat(receipt.rejectionCode()).isEqualTo("BANK_REQUEST_REJECTED");
        handler.set(exchange -> respondBytes(exchange, 400,
                "private bank error 4111111111111111".getBytes(StandardCharsets.UTF_8)));
        assertThat(gateway.submit(instruction()).rejectionCode()).isEqualTo("BANK_HTTP_400");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 408, 409, 429, 500, 502, 503})
    void operationalErrorsRemainRetryableWithoutLeakingErrorBodies(int status) {
        handler.set(exchange -> respondBytes(exchange, status,
                "private bank error 4111111111111111".getBytes(StandardCharsets.UTF_8)));
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_UNAVAILABLE");
    }

    @Test
    void responseSizeIsBoundedBeforeJsonDeserialization() {
        handler.set(exchange -> respondBytes(exchange, 200, new byte[256 * 1024 + 1]));
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
    }

    @Test
    void requestDeadlineIncludesSlowResponseBody() {
        properties.setRequestTimeout(Duration.ofMillis(100));
        handler.set(exchange -> {
            exchange.sendResponseHeaders(200, 10);
            exchange.getResponseBody().write('x');
            exchange.getResponseBody().flush();
            try {
                Thread.sleep(350);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_UNAVAILABLE");
    }

    @Test
    void duplicateRecoveryUsesTheRemainingOriginalDeadline() {
        properties.setRequestTimeout(Duration.ofMillis(400));
        handler.set(exchange -> {
            if (exchange.getRequestMethod().equals("POST")) {
                try {
                    Thread.sleep(225);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                respondBytes(exchange, 409, new byte[0]);
            } else {
                try {
                    Thread.sleep(225);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
                respond(exchange, 200, pendingReceipt());
            }
        });
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_UNAVAILABLE");
        assertThat(observed).hasSize(2);
    }

    @Test
    void redirectIsRefusedAndNeverFollowed() {
        handler.set(exchange -> {
            exchange.getResponseHeaders().add("Location", "/redirected");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        assertProblem(() -> gateway.submit(instruction()), 502, "BANK_INVALID_RESPONSE");
        assertThat(observed).hasSize(1);
    }

    @Test
    void missingProviderOrCredentialDoesNotSendAnyRequest() {
        assertProblem(() -> gateway.inquire("unknown", commandId), 503, "BANK_NOT_CONFIGURED");
        provider.setBearerToken(" ");
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_NOT_CONFIGURED");
        assertThat(observed).isEmpty();
    }

    @Test
    void insecureUrlsRequireExplicitLoopbackAllowance() {
        properties.setAllowHttp(false);
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_NOT_CONFIGURED");
        properties.setAllowHttp(true);
        provider.setBaseUrl(URI.create("http://example.invalid"));
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_NOT_CONFIGURED");
        assertThat(observed).isEmpty();
    }

    @Test
    void namedTlsBundleMustExist() {
        provider.setSslBundle("missing-bundle");
        assertProblem(() -> gateway.submit(instruction()), 503, "BANK_NOT_CONFIGURED");
        assertThat(observed).isEmpty();
    }

    private BankInstruction instruction() {
        return new BankInstruction(commandId, cardId, clientId, holderId,
                accountId, "TEST-BANK", "bank-account-1", "debit", "PHYSICAL", "PERSON NAME",
                null, "ISSUE", null, CardControls.secureDefaults(),
                List.of(new CardLimit("ONLINE", "DAY", "UAH", 100_00L, 10)), null);
    }

    private BankReceipt pendingReceipt() {
        return new BankReceipt(commandId, "request-1", "PENDING", null, null, null);
    }

    private void respond(HttpExchange exchange, int status, BankReceipt receipt) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        respondBytes(exchange, status, mapper.writeValueAsBytes(receipt));
    }

    private void respondBytes(HttpExchange exchange, int status, byte[] bytes) throws IOException {
        exchange.sendResponseHeaders(status, bytes.length);
        try {
            exchange.getResponseBody().write(bytes);
        } finally {
            exchange.close();
        }
    }

    private void assertProblem(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(CardProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status);
            assertThat(problem.code()).isEqualTo(code);
            assertThat(problem.getMessage()).isEqualTo(code);
            assertThat(problem.getCause()).isNull();
        });
    }

    private record ObservedRequest(
            String method, String path, String idempotencyKey,
            String correlationId, String authorization, String body) {
    }
}
