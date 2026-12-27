package ua.obs.cards.infrastructure.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import io.netty.handler.ssl.ClientAuth;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.AccountReference;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.infrastructure.access.accountwire.Account;
import ua.obs.cards.infrastructure.access.accountwire.AccountDetails;
import ua.obs.cards.infrastructure.access.accountwire.AccountServiceGrpc;
import ua.obs.cards.infrastructure.access.accountwire.AccountStatus;
import ua.obs.cards.infrastructure.access.accountwire.BankAccountType;
import ua.obs.cards.infrastructure.access.accountwire.ReadAccountRequest;
import ua.obs.cards.infrastructure.access.accesswire.CheckProfilePermissionRequest;
import ua.obs.cards.infrastructure.access.accesswire.CheckProfilePermissionResponse;
import ua.obs.cards.infrastructure.access.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.cards.infrastructure.access.accesswire.ResolveProfileAccessRequest;
import ua.obs.cards.infrastructure.access.accesswire.ResolveProfileAccessResponse;
import ua.obs.cards.infrastructure.access.authwire.AccessContextServiceGrpc;
import ua.obs.cards.infrastructure.access.authwire.ResolveAccessContextRequest;
import ua.obs.cards.infrastructure.access.authwire.ResolveAccessContextResponse;
import ua.obs.cards.support.CardTlsMaterial;

/** Real mTLS sockets verify the consumer wire contracts and failure behavior. */
class GrpcBankingAccessTest {
    private static final UUID USER = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final UUID PROFILE = UUID.fromString("01900000-0000-7000-8000-000000000003");
    private static final UUID CLIENT = UUID.fromString("01900000-0000-7000-8000-000000000004");
    private static final UUID ACCOUNT = UUID.fromString("01900000-0000-7000-8000-000000000005");
    private static CardTlsMaterial tls;
    private final AtomicReference<ResolveAccessContextRequest> authenticationRequest = new AtomicReference<>();
    private final AtomicReference<CheckProfilePermissionRequest> permissionRequest = new AtomicReference<>();
    private final AtomicReference<ReadAccountRequest> accountRequest = new AtomicReference<>();
    private final AtomicReference<ResolveAccessContextResponse> context = new AtomicReference<>();
    private final AtomicReference<ResolveProfileAccessResponse> membership = new AtomicReference<>();
    private final AtomicReference<Account> account = new AtomicReference<>();
    private final AtomicBoolean permission = new AtomicBoolean(true);
    private final AtomicBoolean invalidToken = new AtomicBoolean();
    private final AtomicInteger checks = new AtomicInteger();
    private Server server;
    private GrpcBankingAccess access;

    @BeforeAll
    static void certificates() throws Exception {
        tls = new CardTlsMaterial();
    }

    @AfterAll
    static void deleteCertificates() throws Exception {
        tls.close();
    }

    @BeforeEach
    void startDependencies() throws Exception {
        context.set(ResolveAccessContextResponse.newBuilder().setUserId(USER.toString()).setSessionId(SESSION.toString())
                .setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString()).build());
        membership.set(ResolveProfileAccessResponse.newBuilder().setAllowed(true).setUserId(USER.toString())
                .setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString()).build());
        account.set(Account.newBuilder().setId(ACCOUNT.toString()).setRevision(1).setData(AccountDetails.newBuilder()
                .setClientId(CLIENT.toString()).setProviderCode("bank-a").setBankAccountId("bank-account-one")
                .setCurrencyCode("UAH").setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE)
                .setBankAccountType(BankAccountType.BANK_ACCOUNT_TYPE_CURRENT)).build());
        server = NettyServerBuilder.forPort(0).sslContext(GrpcSslContexts
                .forServer(tls.server.certificate().toFile(), tls.server.key().toFile())
                .trustManager(tls.caCertificate.toFile()).clientAuth(ClientAuth.REQUIRE).build())
                .addService(new AccessContextServiceGrpc.AccessContextServiceImplBase() {
                    @Override
                    public void resolveAccessContext(ResolveAccessContextRequest request,
                                                     StreamObserver<ResolveAccessContextResponse> observer) {
                        authenticationRequest.set(request);
                        if (invalidToken.get()) {
                            observer.onError(Status.UNAUTHENTICATED.asRuntimeException());
                        } else {
                            reply(observer, context.get());
                        }
                    }
                }).addService(new CorporateProfileAccessServiceGrpc.CorporateProfileAccessServiceImplBase() {
                    @Override
                    public void resolveProfileAccess(ResolveProfileAccessRequest request,
                                                     StreamObserver<ResolveProfileAccessResponse> observer) {
                        checks.incrementAndGet();
                        reply(observer, membership.get());
                    }

                    @Override
                    public void checkProfilePermission(CheckProfilePermissionRequest request,
                                                       StreamObserver<CheckProfilePermissionResponse> observer) {
                        permissionRequest.set(request);
                        reply(observer, CheckProfilePermissionResponse.newBuilder().setAllowed(permission.get()).build());
                    }
                }).addService(new AccountServiceGrpc.AccountServiceImplBase() {
                    @Override
                    public void readAccount(ReadAccountRequest request, StreamObserver<Account> observer) {
                        accountRequest.set(request);
                        if (account.get() == null) {
                            observer.onError(Status.NOT_FOUND.asRuntimeException());
                        } else {
                            reply(observer, account.get());
                        }
                    }
                }).build().start();
        String address = "localhost:" + server.getPort();
        access = new GrpcBankingAccess(new DependencyProperties(address, address, address,
                tls.client.certificate().toString(), tls.client.key().toString(), tls.caCertificate.toString()));
    }

    @AfterEach
    void stopDependencies() throws Exception {
        access.close();
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void authenticatedIdentityAndPermissionsUseFixedAudienceAndLiveMembership() {
        AccessIdentity identity = access.authenticate("opaque-test-token");
        assertThat(identity).isEqualTo(new AccessIdentity(USER, SESSION, PROFILE, CLIENT));
        assertThat(authenticationRequest.get().getExpectedAudience()).isEqualTo("obs-corporate-api");
        access.require(identity, "ISSUE", "CARDS", CLIENT.toString());
        CheckProfilePermissionRequest request = permissionRequest.get();
        assertThat(request.getFeatureCode()).isEqualTo("CARDS");
        assertThat(request.getAction()).isEqualTo("ISSUE");
        assertThat(request.getResourceType()).isEqualTo("CARDS");
        assertThat(request.getResourceId()).isEqualTo(CLIENT.toString());
        membership.set(membership.get().toBuilder().setAllowed(false).build());
        assertProblem(() -> access.require(identity, "ISSUE", "CARDS", CLIENT.toString()), 403, "ACCESS_DENIED");
        assertThat(checks).hasValue(2);
    }

    @Test
    void foreignEchoedMembershipAndCurrentPermissionDenialFailClosed() {
        AccessIdentity identity = access.authenticate("token");
        permission.set(false);
        assertThat(access.allowed(identity, "READ", "CARD", ACCOUNT.toString())).isFalse();
        permission.set(true);
        membership.set(membership.get().toBuilder().setLegalEntityId(ACCOUNT.toString()).build());
        assertThat(access.allowed(identity, "READ", "CARD", ACCOUNT.toString())).isFalse();
    }

    @Test
    void invalidTokenBaseContextAndMalformedIdsCannotAuthenticate() {
        invalidToken.set(true);
        assertProblem(() -> access.authenticate("token"), 401, "INVALID_ACCESS_TOKEN");
        invalidToken.set(false);
        context.set(context.get().toBuilder().clearProfileId().clearLegalEntityId().build());
        assertProblem(() -> access.authenticate("token"), 503, "INVALID_ACCESS_CONTEXT");
        context.set(context.get().toBuilder().setProfileId(PROFILE.toString()).setLegalEntityId(CLIENT.toString())
                .setUserId(UUID.randomUUID().toString()).build());
        assertProblem(() -> access.authenticate("token"), 503, "INVALID_ACCESS_CONTEXT");
    }

    @Test
    void accountReferenceIsOwnedActiveAndOfAnIssuableType() {
        AccountReference reference = access.requireIssuable(CLIENT, ACCOUNT, "bank-a");
        assertThat(reference).isEqualTo(new AccountReference(ACCOUNT, "bank-account-one", "UAH"));
        assertThat(accountRequest.get().getClientId()).isEqualTo(CLIENT.toString());
        assertThat(accountRequest.get().getAccountId()).isEqualTo(ACCOUNT.toString());
        account.set(account.get().toBuilder().setData(account.get().getData().toBuilder()
                .setBankAccountType(BankAccountType.BANK_ACCOUNT_TYPE_CARD)).build());
        assertThat(access.requireIssuable(CLIENT, ACCOUNT, "bank-a")).isEqualTo(reference);
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-b"), 409, "ACCOUNT_REFERENCE_MISMATCH");
        account.set(account.get().toBuilder().setData(account.get().getData().toBuilder()
                .setStatus(AccountStatus.ACCOUNT_STATUS_BLOCKED)).build());
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 409, "ACCOUNT_NOT_ISSUABLE");
        account.set(account.get().toBuilder().setData(account.get().getData().toBuilder()
                .setStatus(AccountStatus.ACCOUNT_STATUS_ACTIVE).setBankAccountType(BankAccountType.BANK_ACCOUNT_TYPE_LOAN)).build());
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 409, "ACCOUNT_NOT_ISSUABLE");
    }

    @Test
    void foreignMissingAndMalformedAccountSnapshotsAreRejected() {
        Account valid = account.get();
        account.set(valid.toBuilder().setData(valid.getData().toBuilder().setClientId(USER.toString())).build());
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 409, "ACCOUNT_REFERENCE_MISMATCH");
        account.set(valid.toBuilder().setData(valid.getData().toBuilder().setCurrencyCode("bad")).build());
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 503, "INVALID_ACCOUNT_SNAPSHOT");
        account.set(null);
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 404, "ACCOUNT_NOT_FOUND");
    }

    @Test
    void dependencyFailureCannotReuseAPreviousPositiveDecision() throws Exception {
        AccessIdentity identity = access.authenticate("token");
        access.require(identity, "READ", "CARD", ACCOUNT.toString());
        server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        assertProblem(() -> access.authenticate("token"), 503, "ACCESS_SERVICE_UNAVAILABLE");
        assertProblem(() -> access.require(identity, "READ", "CARD", ACCOUNT.toString()), 503, "ACCESS_SERVICE_UNAVAILABLE");
        assertProblem(() -> access.requireIssuable(CLIENT, ACCOUNT, "bank-a"), 503, "ACCOUNT_SERVICE_UNAVAILABLE");
    }

    @Test
    void dependencyServerRequiresAClientCertificate() throws Exception {
        ManagedChannel anonymous = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(GrpcSslContexts.forClient().trustManager(tls.caCertificate.toFile()).build()).build();
        try {
            assertThatThrownBy(() -> AccessContextServiceGrpc.newBlockingStub(anonymous)
                    .withDeadlineAfter(2, TimeUnit.SECONDS).resolveAccessContext(
                            ResolveAccessContextRequest.newBuilder().setAccessToken("token")
                                    .setExpectedAudience("obs-corporate-api").build()))
                    .isInstanceOf(io.grpc.StatusRuntimeException.class);
            assertThat(authenticationRequest.get()).isNull();
        } finally {
            anonymous.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void partialConfigurationIsRejectedAndUnconfiguredDependenciesStayUnavailable() {
        assertThatThrownBy(() -> new GrpcBankingAccess(new DependencyProperties("localhost:1", "", "", "", "", "")))
                .isInstanceOf(IllegalArgumentException.class);
        GrpcBankingAccess unconfigured = new GrpcBankingAccess(new DependencyProperties("", "", "", "", "", ""));
        assertProblem(() -> unconfigured.authenticate("token"), 503, "ACCESS_SERVICE_UNAVAILABLE");
        unconfigured.close();
    }

    private static <T> void reply(StreamObserver<T> observer, T response) {
        observer.onNext(response);
        observer.onCompleted();
    }

    private static void assertProblem(Runnable operation, int status, String code) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(CardProblem.class, problem -> {
            assertThat(problem.httpStatus()).isEqualTo(status);
            assertThat(problem.code()).isEqualTo(code);
        });
    }
}
