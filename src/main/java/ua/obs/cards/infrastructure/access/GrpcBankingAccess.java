package ua.obs.cards.infrastructure.access;

import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.NettyChannelBuilder;
import io.netty.handler.ssl.SslContext;
import jakarta.annotation.PreDestroy;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.access.AccessIdentity;
import ua.obs.cards.application.access.AccountDirectory;
import ua.obs.cards.application.access.AccountReference;
import ua.obs.cards.application.access.CardAccess;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.infrastructure.access.accountwire.Account;
import ua.obs.cards.infrastructure.access.accountwire.AccountDetails;
import ua.obs.cards.infrastructure.access.accountwire.AccountServiceGrpc;
import ua.obs.cards.infrastructure.access.accountwire.AccountStatus;
import ua.obs.cards.infrastructure.access.accountwire.BankAccountType;
import ua.obs.cards.infrastructure.access.accountwire.ReadAccountRequest;
import ua.obs.cards.infrastructure.access.accesswire.CheckProfilePermissionRequest;
import ua.obs.cards.infrastructure.access.accesswire.CorporateProfileAccessServiceGrpc;
import ua.obs.cards.infrastructure.access.accesswire.ResolveProfileAccessRequest;
import ua.obs.cards.infrastructure.access.accesswire.ResolveProfileAccessResponse;
import ua.obs.cards.infrastructure.access.authwire.AccessContextServiceGrpc;
import ua.obs.cards.infrastructure.access.authwire.ResolveAccessContextRequest;
import ua.obs.cards.infrastructure.access.authwire.ResolveAccessContextResponse;

/** Owns live identity/permission checks and verified account references through mTLS. */
@Component
public final class GrpcBankingAccess implements CardAccess, AccountDirectory {
    private static final String CORPORATE_AUDIENCE = "obs-corporate-api";
    private ManagedChannel authChannel;
    private ManagedChannel accessChannel;
    private ManagedChannel accountChannel;

    public GrpcBankingAccess(DependencyProperties properties) {
        properties.validate();
        if (!properties.configured()) {
            return;
        }
        try {
            SslContext tls = GrpcSslContexts.forClient().trustManager(new File(properties.ca()))
                    .keyManager(new File(properties.certificate()), new File(properties.privateKey())).build();
            authChannel = channel(properties.auth(), tls, 16384);
            accessChannel = channel(properties.access(), tls, 16384);
            accountChannel = channel(properties.accounts(), tls, 65536);
        } catch (Exception exception) {
            close();
            throw new IllegalStateException("Invalid dependency mTLS configuration", exception);
        }
    }

    @Override
    public AccessIdentity authenticate(String token) {
        if (token == null || token.isBlank() || token.length() > 8192
                || token.chars().anyMatch(Character::isWhitespace)) {
            throw new CardProblem(401, "INVALID_ACCESS_TOKEN");
        }
        if (authChannel == null) {
            throw unavailable();
        }
        try {
            ResolveAccessContextResponse response = AccessContextServiceGrpc.newBlockingStub(authChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveAccessContext(
                            ResolveAccessContextRequest.newBuilder().setAccessToken(token)
                                    .setExpectedAudience(CORPORATE_AUDIENCE).build());
            return new AccessIdentity(identifier(response.getUserId()), identifier(response.getSessionId()),
                    identifier(response.getProfileId()), identifier(response.getLegalEntityId()));
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.UNAUTHENTICATED) {
                throw new CardProblem(401, "INVALID_ACCESS_TOKEN");
            }
            throw unavailable();
        } catch (IllegalArgumentException exception) {
            throw new CardProblem(503, "INVALID_ACCESS_CONTEXT");
        }
    }

    @Override
    public void require(AccessIdentity identity, String action, String resourceType, String resourceId) {
        if (!allowed(identity, action, resourceType, resourceId)) {
            throw new CardProblem(403, "ACCESS_DENIED");
        }
    }

    @Override
    public boolean allowed(AccessIdentity identity, String action, String resourceType, String resourceId) {
        if (identity == null) {
            throw new CardProblem(401, "AUTHENTICATION_REQUIRED");
        }
        if (accessChannel == null) {
            throw unavailable();
        }
        try {
            ResolveProfileAccessResponse membership = CorporateProfileAccessServiceGrpc.newBlockingStub(accessChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).resolveProfileAccess(
                            ResolveProfileAccessRequest.newBuilder().setUserId(identity.userId().toString())
                                    .setProfileId(identity.profileId().toString()).build());
            if (!membership.getAllowed() || !identity.userId().toString().equals(membership.getUserId())
                    || !identity.profileId().toString().equals(membership.getProfileId())
                    || !identity.clientId().toString().equals(membership.getLegalEntityId())) {
                return false;
            }
            CheckProfilePermissionRequest permission = CheckProfilePermissionRequest.newBuilder()
                    .setUserId(identity.userId().toString()).setProfileId(identity.profileId().toString())
                    .setLegalEntityId(identity.clientId().toString()).setFeatureCode("CARDS")
                    .setAction(action).setResourceType(resourceType).setResourceId(resourceId).build();
            return CorporateProfileAccessServiceGrpc.newBlockingStub(accessChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).checkProfilePermission(permission).getAllowed();
        } catch (StatusRuntimeException exception) {
            throw unavailable();
        }
    }

    @Override
    public AccountReference requireIssuable(UUID clientId, UUID accountId, String providerCode) {
        if (clientId == null || accountId == null || providerCode == null || providerCode.isBlank()) {
            throw new CardProblem(400, "INVALID_ACCOUNT_REFERENCE");
        }
        if (accountChannel == null) {
            throw new CardProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        }
        try {
            Account account = AccountServiceGrpc.newBlockingStub(accountChannel)
                    .withDeadlineAfter(1500, TimeUnit.MILLISECONDS).readAccount(ReadAccountRequest.newBuilder()
                            .setClientId(clientId.toString()).setAccountId(accountId.toString()).build());
            AccountDetails data = account.getData();
            if (!account.hasData() || !accountId.toString().equals(account.getId())
                    || !clientId.toString().equals(data.getClientId())
                    || !providerCode.equals(data.getProviderCode())) {
                throw new CardProblem(409, "ACCOUNT_REFERENCE_MISMATCH");
            }
            if (data.getStatus() != AccountStatus.ACCOUNT_STATUS_ACTIVE
                    || (data.getBankAccountType() != BankAccountType.BANK_ACCOUNT_TYPE_CURRENT
                    && data.getBankAccountType() != BankAccountType.BANK_ACCOUNT_TYPE_CARD)) {
                throw new CardProblem(409, "ACCOUNT_NOT_ISSUABLE");
            }
            if (data.getBankAccountId().isBlank() || data.getBankAccountId().length() > 128
                    || data.getBankAccountId().codePoints().anyMatch(Character::isISOControl)
                    || !data.getCurrencyCode().matches("[A-Z]{3}")) {
                throw new CardProblem(503, "INVALID_ACCOUNT_SNAPSHOT");
            }
            return new AccountReference(accountId, data.getBankAccountId(), data.getCurrencyCode());
        } catch (StatusRuntimeException exception) {
            if (exception.getStatus().getCode() == Status.Code.NOT_FOUND) {
                throw new CardProblem(404, "ACCOUNT_NOT_FOUND");
            }
            throw new CardProblem(503, "ACCOUNT_SERVICE_UNAVAILABLE");
        }
    }

    private static ManagedChannel channel(String address, SslContext tls, int maxMessageSize) {
        return NettyChannelBuilder.forTarget(address).sslContext(tls).maxInboundMessageSize(maxMessageSize).build();
    }

    private static UUID identifier(String value) {
        UUID id = UUID.fromString(value);
        if (id.version() != 7 || id.variant() != 2 || !id.toString().equals(value)) {
            throw new IllegalArgumentException("Invalid Auth identifier");
        }
        return id;
    }

    private static CardProblem unavailable() {
        return new CardProblem(503, "ACCESS_SERVICE_UNAVAILABLE");
    }

    @PreDestroy
    public void close() {
        if (authChannel != null) {
            authChannel.shutdownNow();
        }
        if (accessChannel != null) {
            accessChannel.shutdownNow();
        }
        if (accountChannel != null) {
            accountChannel.shutdownNow();
        }
    }
}
