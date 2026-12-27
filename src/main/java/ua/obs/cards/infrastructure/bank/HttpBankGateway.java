package ua.obs.cards.infrastructure.bank;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLParameters;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import ua.obs.cards.application.bank.BankGateway;
import ua.obs.cards.application.bank.BankInstruction;
import ua.obs.cards.application.bank.BankReceipt;
import ua.obs.cards.application.bank.PanPolicy;
import ua.obs.cards.domain.CardProblem;
import ua.obs.tls.HybridTls;

public final class HttpBankGateway implements BankGateway, AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final Set<String> OUTCOMES = Set.of("PENDING", "COMPLETED", "REJECTED");
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private final BankClientProperties properties;
    private final ObjectMapper objectMapper;
    private final SslBundles sslBundles;
    private final PanPolicy panPolicy;
    private final ConcurrentMap<String, HttpClient> clients = new ConcurrentHashMap<>();

    public HttpBankGateway(
            BankClientProperties properties,
            ObjectMapper objectMapper,
            SslBundles sslBundles, PanPolicy panPolicy) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.sslBundles = sslBundles;
        this.panPolicy = panPolicy;
    }

    @Override
    public BankReceipt submit(BankInstruction instruction) {
        if (instruction == null || instruction.commandId() == null) {
            throw new CardProblem(400, "INVALID_BANK_INSTRUCTION");
        }
        BankClientProperties.Provider provider = configuredProvider(instruction.providerCode());
        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(instruction);
        } catch (JacksonException exception) {
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        }
        HttpRequest request = request(provider, instruction.commandId(), endpoint(provider, ""))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        return exchange(instruction.providerCode(), provider, instruction.commandId(), request);
    }

    @Override
    public BankReceipt inquire(String providerCode, UUID commandId) {
        if (commandId == null) {
            throw new CardProblem(400, "INVALID_BANK_INSTRUCTION");
        }
        BankClientProperties.Provider provider = configuredProvider(providerCode);
        HttpRequest request = request(provider, commandId, endpoint(provider, "/" + commandId))
                .GET()
                .build();
        return exchange(providerCode, provider, commandId, request);
    }

    private HttpRequest.Builder request(
            BankClientProperties.Provider provider, UUID commandId, URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(properties.getRequestTimeout())
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + provider.getBearerToken())
                .header("Idempotency-Key", commandId.toString())
                .header("X-Correlation-Id", commandId.toString());
    }

    private BankReceipt exchange(
            String providerCode,
            BankClientProperties.Provider provider,
            UUID commandId,
            HttpRequest request) {
        HttpClient client = clients.computeIfAbsent(providerCode, code -> createClient(provider));
        long deadline = System.nanoTime() + properties.getRequestTimeout().toNanos();
        HttpResponse<byte[]> response = send(client, request, deadline);
        if (response.statusCode() == 409 && request.method().equals("POST")) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new CardProblem(503, "BANK_UNAVAILABLE");
            }
            HttpRequest inquiry = request(provider, commandId, endpoint(provider, "/" + commandId))
                    .timeout(Duration.ofNanos(remaining)).GET().build();
            response = send(client, inquiry, deadline);
        }
        BankReceipt receipt = decode(commandId, response);
        if (receipt.card() != null && receipt.card().pan() != null) {
            panPolicy.requireIssuer(providerCode);
        }
        return receipt;
    }

    private HttpResponse<byte[]> send(HttpClient client, HttpRequest request, long deadline) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        }
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(
                request, response -> new BoundedResponseSubscriber());
        try {
            return pending.get(remaining, TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            pending.cancel(true);
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        } catch (InterruptedException exception) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        } catch (ExecutionException exception) {
            if (hasOversizedResponseCause(exception)) {
                throw new CardProblem(502, "BANK_INVALID_RESPONSE");
            }
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        }
    }

    private BankReceipt decode(UUID commandId, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        if (status == 408 || status == 429 || status >= 500) {
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        }
        if (status == 400 || status == 422) {
            BankReceipt reportedReceipt;
            try {
                reportedReceipt = objectMapper.readValue(response.body(), BankReceipt.class);
            } catch (JacksonException exception) {
                // The HTTP status supplies a safe semantic rejection without using an error body.
                reportedReceipt = null;
            }
            if (reportedReceipt != null) {
                BankReceipt receipt = verifiedReceipt(commandId, reportedReceipt);
                if (!"REJECTED".equals(receipt.outcome())) {
                    throw new CardProblem(502, "BANK_INVALID_RESPONSE");
                }
                return receipt;
            }
            return new BankReceipt(commandId, commandId.toString(), "REJECTED", "BANK_HTTP_" + status, null, null);
        }
        if (status >= 400 && status < 500) {
            throw new CardProblem(503, "BANK_UNAVAILABLE");
        }
        if (status < 200 || status >= 300) {
            throw new CardProblem(502, "BANK_INVALID_RESPONSE");
        }
        BankReceipt receipt;
        try {
            receipt = objectMapper.readValue(response.body(), BankReceipt.class);
        } catch (JacksonException exception) {
            throw new CardProblem(502, "BANK_INVALID_RESPONSE");
        }
        return verifiedReceipt(commandId, receipt);
    }

    private BankReceipt verifiedReceipt(UUID commandId, BankReceipt receipt) {
        if (receipt == null
                || !commandId.equals(receipt.commandId())
                || !OUTCOMES.contains(receipt.outcome() == null ? "" : receipt.outcome())
                || !safeReference(receipt.requestId(), 128)
                || (receipt.walletReference() != null && !safeReference(receipt.walletReference(), 256))
                || (receipt.card() != null && receipt.card().bankCardId() != null
                    && !safeReference(receipt.card().bankCardId(), 128))) {
            throw new CardProblem(502, "BANK_INVALID_RESPONSE");
        }
        String rejectionCode = null;
        if ("REJECTED".equals(receipt.outcome())) {
            String reportedCode = receipt.rejectionCode();
            rejectionCode = reportedCode != null && reportedCode.matches("[A-Z][A-Z0-9_]{0,63}")
                    ? reportedCode : "BANK_REQUEST_REJECTED";
        }
        return new BankReceipt(receipt.commandId(), receipt.requestId(), receipt.outcome(),
                rejectionCode, receipt.card(), receipt.walletReference());
    }

    private boolean safeReference(String value, int maxLength) {
        return value != null && value.length() <= maxLength && value.matches("[A-Za-z0-9_.:-]+");
    }

    private BankClientProperties.Provider configuredProvider(String providerCode) {
        BankClientProperties.Provider provider = providerCode == null || properties.getProviders() == null
                ? null : properties.getProviders().get(providerCode);
        if (provider == null
                || provider.getBaseUrl() == null
                || provider.getBearerToken() == null
                || provider.getBearerToken().isBlank()
                || provider.getBearerToken().length() > 8192
                || provider.getBearerToken().chars().anyMatch(character -> character < 33 || character > 126)
                || !validDuration(properties.getConnectTimeout(), Duration.ofSeconds(30))
                || !validDuration(properties.getRequestTimeout(), Duration.ofMinutes(2))) {
            throw new CardProblem(503, "BANK_NOT_CONFIGURED");
        }
        URI baseUrl = provider.getBaseUrl();
        String host = baseUrl.getHost();
        boolean https = "https".equalsIgnoreCase(baseUrl.getScheme());
        boolean localHttp = properties.isAllowHttp() && "http".equalsIgnoreCase(baseUrl.getScheme())
                && host != null && LOOPBACK_HOSTS.contains(host.toLowerCase(java.util.Locale.ROOT));
        if ((!https && !localHttp)
                || host == null || host.isBlank()
                || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null
                || baseUrl.getFragment() != null) {
            throw new CardProblem(503, "BANK_NOT_CONFIGURED");
        }
        return provider;
    }

    private boolean validDuration(Duration value, Duration maximum) {
        return value != null && value.compareTo(Duration.ofMillis(10)) >= 0
                && value.compareTo(maximum) <= 0;
    }

    private URI endpoint(BankClientProperties.Provider provider, String suffix) {
        String base = provider.getBaseUrl().toString().replaceAll("/+$", "");
        return URI.create(base + "/v1/card-commands" + suffix);
    }

    private HttpClient createClient(BankClientProperties.Provider provider) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER);
        SSLParameters sslParameters = new SSLParameters();
        sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
        HybridTls.configure(sslParameters);
        String bundleName = provider.getSslBundle();
        if (bundleName != null && !bundleName.isBlank()) {
            if (sslBundles == null) {
                throw new CardProblem(503, "BANK_NOT_CONFIGURED");
            }
            try {
                SslBundle bundle = sslBundles.getBundle(bundleName);
                if (bundle.getOptions().getCiphers() != null) {
                    sslParameters.setCipherSuites(bundle.getOptions().getCiphers());
                }
                builder.sslContext(bundle.createSslContext());
            } catch (RuntimeException exception) {
                throw new CardProblem(503, "BANK_NOT_CONFIGURED");
            }
        }
        return builder.sslParameters(sslParameters).build();
    }

    private boolean hasOversizedResponseCause(Throwable exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof OversizedResponseException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    @Override
    public void close() {
        clients.values().forEach(HttpClient::shutdownNow);
    }

    private static final class BoundedResponseSubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer item : items) {
                int bytes = item.remaining();
                if (bytes > MAX_RESPONSE_BYTES - buffer.size()) {
                    subscription.cancel();
                    result.completeExceptionally(new OversizedResponseException());
                    return;
                }
                byte[] chunk = new byte[bytes];
                item.get(chunk);
                buffer.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(buffer.toByteArray());
        }
    }

    private static final class OversizedResponseException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
