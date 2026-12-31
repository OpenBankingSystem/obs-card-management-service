package ua.obs.cards.web.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.CardAccess;
import ua.obs.cards.domain.CardProblem;

// These settings load no application.properties, so the test profile must be named here.
@org.springframework.test.context.ActiveProfiles("test")
@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {HttpSecurityConfiguration.class, HttpSecurityConfigurationTest.TestConfiguration.class})
@TestPropertySource(properties = {
        "cards.pan.issuer-providers=",
        "cards.workloads.readers=spiffe://cards.test/reader",
        "cards.workloads.writers=spiffe://cards.test/writer",
        "cards.workloads.bank-callbacks=spiffe://cards.test/bank",
        "cards.workloads.tokenizers=spiffe://cards.test/tokenizer",
        "cards.workloads.detokenizers=spiffe://cards.test/resolver"
})
class HttpSecurityConfigurationTest {
    private static final String INTERNAL = "/internal/v1/clients/client-one";
    private static final String READER = "spiffe://cards.test/reader";
    private static final String WRITER = "spiffe://cards.test/writer";
    private static final String BANK = "spiffe://cards.test/bank";
    private static final String RESOLVER = "spiffe://cards.test/resolver";
    @Autowired private WebApplicationContext context;
    @Autowired private CardAccess access;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        reset(access);
        UUID id = UUID.fromString("01900000-0000-7000-8000-000000000001");
        when(access.authenticate("valid")).thenReturn(new AccessIdentity(id, id, id, id));
        when(access.authenticate("expired")).thenThrow(new CardProblem(401, "INVALID_ACCESS_TOKEN"));
        when(access.authenticate("unavailable")).thenThrow(new CardProblem(503, "ACCESS_SERVICE_UNAVAILABLE"));
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void publicEndpointsResolveBearerThroughAuthAndDoNotTrustIdentityHeaders() throws Exception {
        mvc.perform(get("/api/v1/cards").header("Authorization", "Bearer valid")
                        .header("X-User-Id", "spoofed").header("X-Client-Id", "spoofed"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string("01900000-0000-7000-8000-000000000001"));
        verify(access).authenticate("valid");
    }

    @Test
    void malformedAndRepeatedAuthorizationHeadersNeverReachAuth() throws Exception {
        mvc.perform(get("/api/v1/cards")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/cards").header("Authorization", "Bearer one", "Bearer two"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/cards").header("Authorization", "Bearer one two"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }

    @Test
    void expiredSessionAndDependencyFailurePreserveFailureStatuses() throws Exception {
        mvc.perform(get("/api/v1/cards").header("Authorization", "Bearer expired"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/cards").header("Authorization", "Bearer unavailable"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void machineRoutesRequireCertificateEvenWithValidBearerAndSpoofedWorkloadHeaders() throws Exception {
        mvc.perform(get(INTERNAL + "/cards").header("Authorization", "Bearer valid")
                        .header("X-Workload-Identity", READER).header("X-Forwarded-Client-Cert", READER))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }

    @Test
    void readerWriterAndCallbackRolesAreCheckedPerEndpoint() throws Exception {
        mvc.perform(certified(get(INTERNAL + "/cards"), READER)).andExpect(status().isOk())
                .andExpect(content().string(READER));
        mvc.perform(certified(get(INTERNAL + "/cards/card-one/commands/command-one"), READER))
                .andExpect(status().isOk());
        mvc.perform(certified(post(INTERNAL + "/cards/issue"), READER)).andExpect(status().isForbidden());
        mvc.perform(certified(post(INTERNAL + "/cards/issue"), WRITER)).andExpect(status().isOk());
        mvc.perform(certified(post(INTERNAL + "/stored-cards/token/rotate"), WRITER)).andExpect(status().isOk());
        mvc.perform(certified(delete(INTERNAL + "/stored-cards/token"), WRITER)).andExpect(status().isOk());
        mvc.perform(certified(post(INTERNAL + "/stored-cards/token/confirm"), WRITER)).andExpect(status().isForbidden());
        mvc.perform(certified(post(INTERNAL + "/stored-cards/token/confirm"), BANK)).andExpect(status().isOk());
        mvc.perform(certified(post("/bank/v1/clients/client-one/commands/command-one/result"), BANK))
                .andExpect(status().isOk());
        mvc.perform(certified(post("/bank/v1/clients/client-one/commands/command-one/result"), WRITER))
                .andExpect(status().isForbidden());
    }

    @Test
    void disablesDirectCustomerEnrollmentByDefaultAndSeparatesMachineEnrollmentFromOtherRoles() throws Exception {
        mvc.perform(post("/api/v1/stored-cards").header("Authorization", "Bearer valid").content("unread"))
                .andExpect(status().isForbidden()).andExpect(content().json("{\"code\":\"PAN_ENROLLMENT_DISABLED\"}"));
        String path = INTERNAL + "/stored-cards";
        for (String role : List.of(WRITER, READER, BANK, RESOLVER)) {
            mvc.perform(certified(post(path), role)).andExpect(status().isForbidden());
        }
        String tokenizer = "spiffe://cards.test/tokenizer";
        mvc.perform(certified(post(path), tokenizer)).andExpect(status().isOk());
        mvc.perform(certified(post(path + "/token/confirm"), tokenizer)).andExpect(status().isForbidden());
        mvc.perform(certified(post("/vault/v1/clients/client-one/tokens/token/resolve"), tokenizer))
                .andExpect(status().isForbidden());
        verifyNoInteractions(access);
    }

    @Test
    void onlyTheSeparateDetokenizerAllowlistCanResolvePan() throws Exception {
        String resolve = "/vault/v1/clients/client-one/tokens/token-one/resolve";
        for (String role : List.of(READER, WRITER, BANK)) {
            mvc.perform(certified(post(resolve), role)).andExpect(status().isForbidden());
        }
        mvc.perform(certified(post(resolve), RESOLVER)).andExpect(status().isOk());
        mvc.perform(post(resolve).header("Authorization", "Bearer valid")).andExpect(status().isUnauthorized());
    }

    @Test
    void unknownPublicSensitiveRoutesAndMethodsAreDenied() throws Exception {
        for (String suffix : List.of("confirm", "rotate", "resolve")) {
            mvc.perform(post("/api/v1/stored-cards/token/" + suffix).header("Authorization", "Bearer valid"))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(certified(get(INTERNAL + "/stored-cards/token/resolve"), RESOLVER))
                .andExpect(status().isUnauthorized());
        mvc.perform(certified(delete(INTERNAL + "/cards/card-one"), WRITER))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(access);
    }

    @Test
    void insecureAmbiguousAndExpiredCertificatesAreRejected() throws Exception {
        mvc.perform(certified(get(INTERNAL + "/cards"), READER).secure(false)).andExpect(status().isUnauthorized());
        mvc.perform(certified(get(INTERNAL + "/cards"), READER, WRITER)).andExpect(status().isUnauthorized());
        X509Certificate expired = certificate(READER);
        doThrow(new CertificateExpiredException()).when(expired).checkValidity();
        mvc.perform(get(INTERNAL + "/cards").secure(true)
                        .requestAttr("jakarta.servlet.request.X509Certificate", new X509Certificate[] {expired}))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void healthRemainsPublicAndWorkloadConfigurationRejectsCnAndHeaders() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        assertThat(WorkloadProperties.validIdentity("CN=reader")).isFalse();
        assertThat(WorkloadProperties.validIdentity("spiffe://cards.test/reader?role=writer")).isFalse();
        assertThat(WorkloadProperties.validIdentity("spiffe://cards.test/" + "a".repeat(240))).isFalse();
        assertThat(WorkloadProperties.validIdentity(READER)).isTrue();
        verifyNoInteractions(access);
    }

    private static MockHttpServletRequestBuilder certified(MockHttpServletRequestBuilder request, String... identities)
            throws Exception {
        return request.secure(true).requestAttr("jakarta.servlet.request.X509Certificate",
                new X509Certificate[] {certificate(identities)});
    }

    private static X509Certificate certificate(String... identities) throws Exception {
        X509Certificate certificate = mock(X509Certificate.class);
        List<List<?>> sans = new ArrayList<>();
        for (String identity : identities) {
            sans.add(List.of(6, identity));
        }
        when(certificate.getSubjectAlternativeNames()).thenReturn(sans);
        return certificate;
    }

    private static MockHttpServletRequestBuilder get(String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).servletPath(path);
    }

    private static MockHttpServletRequestBuilder post(String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).servletPath(path);
    }

    private static MockHttpServletRequestBuilder delete(String path) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(path).servletPath(path);
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    static class TestConfiguration {
        @Bean
        CardAccess cardAccess() {
            return mock(CardAccess.class);
        }

        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    @TestComponent
    static class ProbeController {
        @RequestMapping("/**")
        String identity(@AuthenticationPrincipal Object principal) {
            if (principal instanceof AccessIdentity identity) {
                return identity.userId().toString();
            }
            if (principal instanceof WorkloadIdentity identity) {
                return identity.workload();
            }
            return "health";
        }
    }
}
