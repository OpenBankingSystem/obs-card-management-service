package ua.obs.cards.web.security;

import static org.assertj.core.api.Assertions.*;
import static ua.obs.cards.web.security.HttpsWorkloadSecurityTest.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ua.obs.cards.support.CardTlsMaterial;

/** Real production listener defaults with synthetic clients and no external database. */
@ActiveProfiles("production")
@SpringBootTest(classes = HttpsWorkloadSecurityTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "CARDS_DB_URL=jdbc:postgresql://db.example/obs?sslmode=verify-full",
        "CARDS_CUSTOMER_GATEWAYS=spiffe://cards.test/gateway",
        "CARDS_PAN_ENROLLMENT_GATEWAYS=spiffe://cards.test/enrollment",
        "CARDS_PAN_CUSTOMER_ENROLLMENT=true",
        "CARDS_WRITERS=spiffe://cards.test/writer",
        "management.endpoint.health.group.readiness.include=readinessState",
        // KafkaTransportPolicy runs before the certificates below exist. Nothing connects to Kafka here.
        "spring.kafka.ssl.key-store-location=file:/not-used/kafka.p12",
        "obs.audit.relay-enabled=false"
})
class ProductionTransportTest {
    private static final CardTlsMaterial TLS;
    static {
        try { TLS = new CardTlsMaterial(); }
        catch (Exception failure) { throw new ExceptionInInitializerError(failure); }
    }
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void certificates(DynamicPropertyRegistry properties) {
        properties.add("CARDS_TLS_CERTIFICATE", () -> TLS.server.certificate().toString());
        properties.add("CARDS_TLS_PRIVATE_KEY", () -> TLS.server.key().toString());
        properties.add("CARDS_TLS_CA", () -> TLS.caCertificate.toString());
    }

    @AfterAll static void close() throws Exception { TLS.close(); }

    @Test void publicTrafficRequiresTheCorrectCertificateAndBearer() throws Exception {
        try (HttpClient browser = client(TLS, null);
             HttpClient gateway = client(TLS, TLS.leaf("gateway", "spiffe://cards.test/gateway"));
             HttpClient isolated = client(TLS, TLS.leaf("enrollment", "spiffe://cards.test/enrollment"));
             HttpClient writer = client(TLS, TLS.leaf("writer", "spiffe://cards.test/writer"))) {
            assertThatThrownBy(() -> send(browser, "/api/v1/cards", true)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> send(browser, "/actuator/health", false)).isInstanceOf(IOException.class);
            assertThat(send(gateway, "/api/v1/cards", false)).isEqualTo(401);
            assertThat(send(gateway, "/api/v1/cards", true)).isEqualTo(200);
            assertThat(send(gateway, "/api/v1/stored-cards", true)).isEqualTo(403);
            assertThat(send(isolated, "/api/v1/stored-cards", true)).isEqualTo(200);
            assertThat(send(isolated, "/api/v1/cards", true)).isEqualTo(403);
            assertThat(send(writer, "/api/v1/cards", true)).isEqualTo(403);
        }
    }

    private int send(HttpClient client, String path, boolean bearer) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://localhost:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (path.endsWith("stored-cards")) request.POST(HttpRequest.BodyPublishers.noBody());
        if (bearer) request.header("Authorization", "Bearer valid");
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test void startupRejectsTransportOverridesEvenWithAnAdditionalDevProfile() {
        MockEnvironment dev = new MockEnvironment().withProperty("cards.bank.allow-http", "true");
        dev.setActiveProfiles("dev");
        CardTransportPolicy.validate(dev);
        // No profile and a misspelled one are as strict as production.
        for (String profile : Set.of("production", "prod", "", "prdo")) {
            for (String setting : Set.of("server.ssl.client-auth=WANT", "server.ssl.enabled=false",
                    "server.forward-headers-strategy=framework", "cards.bank.allow-http=true",
                    "spring.datasource.hikari.jdbc-url=jdbc:postgresql://db/cards",
                    "spring.flyway.url=jdbc:postgresql://db/cards?sslmode=require",
                    "spring.datasource.hikari.data-source-properties.sslfactory=override")) {
                String[] pair = setting.split("=", 2);
                MockEnvironment env = secure(profile).withProperty(pair[0], pair[1]);
                assertThatThrownBy(() -> CardTransportPolicy.validate(env)).as(setting).isInstanceOf(IllegalStateException.class);
            }
        }
    }

    @Test void serviceWithoutAProfileRefusesAnInsecureDatabaseAndRequiresClientCertificates() {
        for (String profile : Set.of("", "prdo")) {
            assertThatThrownBy(() -> start(profile, "jdbc:postgresql://db.example/obs"))
                    .hasStackTraceContaining("Card database requires PostgreSQL sslmode=verify-full");
            assertThatThrownBy(() -> start(profile, "jdbc:postgresql://db.example/obs?sslmode=verify-full", "--server.ssl.client-auth=WANT"))
                    .hasStackTraceContaining("Cards require HTTPS, mandatory mTLS");
            // The strict section of application.yml supplies NEED itself: startup gets past the transport policy.
            assertThatThrownBy(() -> start(profile, "jdbc:postgresql://db.example/obs?sslmode=verify-full"))
                    .satisfies(failure -> assertThat(org.assertj.core.util.Throwables.getStackTrace(failure)).doesNotContain("Cards require", "Card database requires"));
        }
    }
    private static void start(String profile, String database, String... more) {
        var arguments = new java.util.ArrayList<>(java.util.List.of("--spring.profiles.active=" + profile, "--CARDS_DB_URL=" + database,
                "--CARDS_DB_USERNAME=unused", "--CARDS_DB_PASSWORD=unused", "--spring.kafka.ssl.key-store-location=file:/not-used/kafka.p12"));
        arguments.addAll(java.util.List.of(more));
        new org.springframework.boot.SpringApplication(ua.obs.cards.CardApplication.class).run(arguments.toArray(String[]::new)).close();
    }

    @Test void databaseRequiresOneUnambiguousVerifyFullSetting() {
        CardTransportPolicy.validate(secure("prod"));
        for (String query : Set.of("", "?sslmode=disable", "?sslmode=require", "?sslmode=verify-ca",
                "?sslmode=verify-full&sslmode=disable", "?sslmode=verify-full&sslfactory=override",
                "?sslmode=verify-full&sslhostnameverifier=override", "?sslmode=verify-full&ssl%6dode=disable",
                "?parameter=sslmode=verify-full", "?sslmode=verify-full#fragment")) {
            MockEnvironment env = secure("prod").withProperty("spring.datasource.url", "jdbc:postgresql://db/cards" + query);
            assertThatThrownBy(() -> CardTransportPolicy.validate(env)).as(query).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test void gatewayRolesCannotAlsoGrantEnrollmentOrPrivilegedOperations() {
        Set<String> same = Set.of("spiffe://cards.test/one");
        assertThatThrownBy(() -> new WorkloadProperties(null, null, null, null, null, null, null, same, same))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WorkloadProperties(null, same, null, null, null, null, null, same, null))
                .isInstanceOf(IllegalArgumentException.class);
        WorkloadProperties roles = new WorkloadProperties(null, same, null, same, null, null, null, null, null);
        assertThatThrownBy(roles::requireSeparatePrivileges).isInstanceOf(IllegalArgumentException.class);
    }

    private MockEnvironment secure(String profile) {
        MockEnvironment env = new MockEnvironment().withProperty("server.ssl.enabled", "true")
                .withProperty("server.ssl.client-auth", "NEED")
                .withProperty("spring.datasource.url", "jdbc:postgresql://db/cards?sslmode=verify-full&sslrootcert=/tls/ca.crt");
        if (Set.of("prod", "production").contains(profile)) env.setActiveProfiles(profile, "dev");
        else if (!profile.isEmpty()) env.setActiveProfiles(profile);
        return env;
    }
}
