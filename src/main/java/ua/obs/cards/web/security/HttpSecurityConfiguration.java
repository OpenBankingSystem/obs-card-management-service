package ua.obs.cards.web.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.CardAccess;
import ua.obs.cards.application.bank.PanPolicy;
import ua.obs.cards.domain.CardProblem;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({WorkloadProperties.class, PanPolicy.class})
public class HttpSecurityConfiguration {
    @Bean
    static org.springframework.beans.factory.config.BeanFactoryPostProcessor cardTransportRequirements(Environment environment) {
        // Validate before Flyway and the pool can connect using an insecure override.
        return factory -> CardTransportPolicy.validate(environment);
    }

    @Bean
    SecurityFilterChain cardsHttpChain(HttpSecurity http, CardAccess access, WorkloadProperties workloads,
                                      PanPolicy panPolicy, Environment environment) throws Exception {
        boolean strict = ua.obs.tls.DeploymentProfile.strict(environment);
        if (strict) {
            workloads.requireSeparatePrivileges();
            if (panPolicy.customerEnrollment() && workloads.panEnrollmentGateways().isEmpty())
                throw new IllegalStateException("Raw PAN enrollment requires a dedicated gateway certificate");
        }
        return http.csrf(csrf -> csrf.disable()).cors(cors -> cors.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable()).formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable()).logout(logout -> logout.disable())
                .headers(Customizer.withDefaults())
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(request -> CardRoutePolicy.role(request.getMethod(), request.getServletPath())
                                == CardRoutePolicy.Role.HEALTH).permitAll()
                        .requestMatchers(request -> CardRoutePolicy.role(request.getMethod(), request.getServletPath())
                                != CardRoutePolicy.Role.DENIED).authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> error(response, 401, "AUTHENTICATION_REQUIRED"))
                        .accessDeniedHandler((request, response, exception) -> error(response, 403, "ACCESS_DENIED")))
                .addFilterBefore(new CardAuthenticationFilter(access, workloads, panPolicy, strict), AnonymousAuthenticationFilter.class).build();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setHeader("Cache-Control", "no-store");
        if (status == 401) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        response.getWriter().write("{\"code\":\"" + code + "\"}");
    }

    static String peerIdentity(HttpServletRequest request) {
        if (!request.isSecure() || !(request.getAttribute("jakarta.servlet.request.X509Certificate")
                instanceof X509Certificate[] chain) || chain.length == 0) {
            return null;
        }
        try {
            X509Certificate certificate = chain[0];
            certificate.checkValidity();
            Collection<List<?>> sans = certificate.getSubjectAlternativeNames();
            if (sans == null) {
                return null;
            }
            Set<String> identities = new HashSet<>();
            for (List<?> san : sans) {
                if (san.size() == 2 && Integer.valueOf(6).equals(san.getFirst())
                        && san.get(1) instanceof String uri && WorkloadProperties.validIdentity(uri)) {
                    identities.add(uri);
                }
            }
            return identities.size() == 1 ? identities.iterator().next() : null;
        } catch (Exception exception) {
            return null;
        }
    }

    private static final class CardAuthenticationFilter extends OncePerRequestFilter {
        private final CardAccess access;
        private final WorkloadProperties workloads;
        private final PanPolicy panPolicy;
        private final boolean strict;

        private CardAuthenticationFilter(CardAccess access, WorkloadProperties workloads, PanPolicy panPolicy, boolean strict) {
            this.access = access;
            this.workloads = workloads;
            this.panPolicy = panPolicy;
            this.strict = strict;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            CardRoutePolicy.Role role = CardRoutePolicy.role(request.getMethod(), request.getServletPath());
            if (role == CardRoutePolicy.Role.HEALTH || role == CardRoutePolicy.Role.DENIED) {
                chain.doFilter(request, response);
                return;
            }
            response.setHeader("Cache-Control", "no-store");
            Object principal;
            if (role == CardRoutePolicy.Role.CUSTOMER) {
                boolean enrollment = "POST".equals(request.getMethod()) && "/api/v1/stored-cards".equals(request.getServletPath());
                if (enrollment && !panPolicy.customerEnrollment()) {
                    error(response, 403, "PAN_ENROLLMENT_DISABLED");
                    return;
                }
                if (strict) {
                    String workload = peerIdentity(request);
                    if (workload == null) {
                        error(response, 401, "WORKLOAD_AUTHENTICATION_REQUIRED");
                        return;
                    }
                    request.setAttribute(ua.obs.cards.audit.AuditHttpFailureFilter.CONTEXT, ua.obs.cards.audit.AuditContext.workload(workload));
                    Set<String> allowed = enrollment ? workloads.panEnrollmentGateways() : workloads.customerGateways();
                    if (!allowed.contains(workload)) {
                        error(response, 403, "WORKLOAD_ACCESS_DENIED");
                        return;
                    }
                }
                List<String> headers = Collections.list(request.getHeaders("Authorization"));
                if (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ")) {
                    error(response, 401, "AUTHENTICATION_REQUIRED");
                    return;
                }
                String token = headers.getFirst().substring(7);
                if (token.isBlank() || token.length() > 8192 || token.chars().anyMatch(Character::isWhitespace)) {
                    error(response, 401, "INVALID_ACCESS_TOKEN");
                    return;
                }
                try {
                    AccessIdentity identity = access.authenticate(token);
                    if (identity == null) {
                        throw new CardProblem(503, "INVALID_ACCESS_CONTEXT");
                    }
                    principal = identity;
                } catch (CardProblem problem) {
                    error(response, problem.httpStatus(), problem.code());
                    return;
                }
            } else {
                String workload = peerIdentity(request);
                if (workload == null) {
                    error(response, 401, "WORKLOAD_AUTHENTICATION_REQUIRED");
                    return;
                }
                request.setAttribute(ua.obs.cards.audit.AuditHttpFailureFilter.CONTEXT,ua.obs.cards.audit.AuditContext.workload(workload));
                Set<String> permitted = switch (role) {
                    case READER -> workloads.readers();
                    case WRITER -> workloads.writers();
                    case TOKENIZER -> workloads.tokenizers();
                    case BANK_CALLBACK -> workloads.bankCallbacks();
                    case DETOKENIZER -> workloads.detokenizers();
                    case RETENTION_REVIEWER -> workloads.retentionReviewers();
                    case RETENTION_ERASER -> workloads.retentionErasers();
                    default -> Set.of();
                };
                if (!permitted.contains(workload)) {
                    error(response, 403, "WORKLOAD_ACCESS_DENIED");
                    return;
                }
                principal = new WorkloadIdentity(workload);
            }
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
            SecurityContextHolder.setContext(context);
            ua.obs.cards.audit.AuditHttpFailureFilter.capture(request,principal);
            try {
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
