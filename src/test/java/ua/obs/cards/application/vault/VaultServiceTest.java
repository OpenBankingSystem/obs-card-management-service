package ua.obs.cards.application.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.CardState;
import ua.obs.cards.domain.vault.StoredCard;
import ua.obs.cards.domain.vault.VaultAudit;
import ua.obs.cards.domain.vault.VaultAuditAction;
import ua.obs.cards.domain.vault.VaultAuditEvent;
import ua.obs.cards.domain.vault.VaultRepository;
import ua.obs.cards.infrastructure.vault.AesGcmVaultCipher;
import ua.obs.cards.infrastructure.vault.VaultProperties;

class VaultServiceTest {
    private static final String PAN = "4111111111111111";
    private static final YearMonth EXPIRY = YearMonth.of(2029, 12);
    private final UUID clientId = UUID.randomUUID();
    private final UUID holderId = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-10T12:00:00Z"), ZoneOffset.UTC);
    private final Map<UUID, StoredCard> storage = new HashMap<>();
    private final List<VaultAuditEvent> events = new ArrayList<>();
    private final VaultRepository repository = mock(VaultRepository.class);
    private final VaultAudit audit = events::add;
    private VaultService service;

    @BeforeEach
    void configureRepository() {
        when(repository.find(any(), any())).thenAnswer(invocation -> {
            UUID requestedClientId = invocation.getArgument(0);
            UUID token = invocation.getArgument(1);
            StoredCard card = storage.get(token);
            return card != null && card.clientId().equals(requestedClientId) ? Optional.of(card) : Optional.empty();
        });
        when(repository.findForUpdate(any(), any())).thenAnswer(invocation -> {
            UUID requestedClientId = invocation.getArgument(0);
            UUID token = invocation.getArgument(1);
            return repository.find(requestedClientId, token);
        });
        when(repository.holderOf(any(), any())).thenAnswer(invocation -> {
            UUID requestedClientId = invocation.getArgument(0);
            UUID token = invocation.getArgument(1);
            return repository.find(requestedClientId, token).map(StoredCard::holderId);
        });
        when(repository.findByFingerprint(any(), any(), any())).thenAnswer(invocation -> {
            UUID requestedClientId = invocation.getArgument(0);
            UUID requestedHolderId = invocation.getArgument(1);
            String fingerprint = invocation.getArgument(2);
            return storage.values().stream().filter(card -> card.clientId().equals(requestedClientId)
                    && card.holderId().equals(requestedHolderId) && card.fingerprint().equals(fingerprint)
                    && card.state() != CardState.REVOKED).findFirst();
        });
        doAnswer(invocation -> {
            StoredCard card = invocation.getArgument(0);
            storage.put(card.token(), card);
            return null;
        }).when(repository).save(any());
        service = serviceWithKey("first");
    }

    @Test
    void enrollmentStoresOnlyEncryptedDataAndIdempotentDuplicatesReturnTheSameToken() {
        SafeStoredCard first = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);
        SafeStoredCard second = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);

        assertThat(second.token()).isEqualTo(first.token());
        assertThat(first.maskedPan()).isEqualTo("************1111");
        assertThat(first.state()).isEqualTo(CardState.REGISTERED);
        assertThat(first.toString()).doesNotContain(PAN);
        assertThat(storage).hasSize(1);
        verify(repository).save(any());
        assertThat(events).extracting(VaultAuditEvent::action)
                .containsExactly(VaultAuditAction.TOKENIZED, VaultAuditAction.DUPLICATE_ENROLLMENT);
        assertThat(events.toString()).doesNotContain(PAN);
    }

    @Test
    void duplicatePanWithDifferentExpiryOrPurposeConflictsWithoutReplacingTheToken() {
        SafeStoredCard enrolled = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);

        assertThatThrownBy(() -> service.enroll(clientId, holderId, PAN, EXPIRY.plusMonths(1), CardPurpose.BOTH))
                .isInstanceOf(CardProblem.class).hasMessage("STORED_CARD_DETAILS_CONFLICT");
        assertThatThrownBy(() -> service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.CREDIT))
                .isInstanceOf(CardProblem.class).hasMessage("STORED_CARD_DETAILS_CONFLICT");
        assertThat(storage).containsOnlyKeys(enrolled.token());
        assertThat(events).hasSize(1);
    }

    @Test
    void fingerprintsDoNotLinkCardsBelongingToDifferentClientsOrHolders() {
        SafeStoredCard first = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);
        SafeStoredCard second = service.enroll(UUID.randomUUID(), holderId, PAN, EXPIRY, CardPurpose.BOTH);
        SafeStoredCard third = service.enroll(clientId, UUID.randomUUID(), PAN, EXPIRY, CardPurpose.BOTH);

        assertThat(List.of(first.token(), second.token(), third.token())).doesNotHaveDuplicates();
        assertThat(storage.values()).extracting(StoredCard::fingerprint).doesNotHaveDuplicates();
        assertThatThrownBy(() -> service.inspect(second.clientId(), first.token()))
                .hasMessage("STORED_CARD_NOT_FOUND");
        assertThatThrownBy(() -> service.resolve(second.clientId(), first.token()))
                .hasMessage("STORED_CARD_NOT_FOUND");
    }

    @Test
    void registeredCardsCannotBeDisclosedForAnyPurpose() {
        for (CardPurpose purpose : CardPurpose.values()) {
            SafeStoredCard enrolled = service.enroll(clientId, UUID.randomUUID(), PAN, EXPIRY, purpose);
            assertThatThrownBy(() -> service.resolve(clientId, enrolled.token()))
                    .isInstanceOfSatisfying(CardProblem.class, problem -> assertThat(problem.httpStatus()).isEqualTo(409))
                    .hasMessage("STORED_CARD_NOT_CONFIRMED");
        }
        assertThat(events).extracting(VaultAuditEvent::action).containsOnly(VaultAuditAction.TOKENIZED);
    }

    @Test
    void lifecycleAuditsDisclosureAndFinalRevocationWithoutRepeatedStateChanges() {
        SafeStoredCard enrolled = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.DEBIT);
        assertThat(service.confirm(clientId, enrolled.token()).state()).isEqualTo(CardState.CONFIRMED);
        assertThat(service.confirm(clientId, enrolled.token()).state()).isEqualTo(CardState.CONFIRMED);
        ResolvedCard resolved = service.resolve(clientId, enrolled.token());
        assertThat(resolved.pan()).isEqualTo(PAN);
        assertThat(service.revoke(clientId, enrolled.token()).state()).isEqualTo(CardState.REVOKED);
        assertThat(service.revoke(clientId, enrolled.token()).state()).isEqualTo(CardState.REVOKED);
        assertThat(service.inspect(clientId, enrolled.token()).state()).isEqualTo(CardState.REVOKED);
        assertThatThrownBy(() -> service.resolve(clientId, enrolled.token())).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> service.confirm(clientId, enrolled.token())).hasMessage("STORED_CARD_REVOKED");
        assertThat(events).extracting(VaultAuditEvent::action).containsExactly(VaultAuditAction.TOKENIZED,
                VaultAuditAction.CONFIRMED, VaultAuditAction.RESOLVED, VaultAuditAction.REVOKED);
    }

    @Test
    void rotationReencryptsUnderTheActiveKeyAndPreservesTokenFingerprintAndCardDetails() {
        SafeStoredCard enrolled = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);
        StoredCard stored = storage.get(enrolled.token());
        byte[] originalCiphertext = stored.encryptedData().ciphertext();
        String originalFingerprint = stored.fingerprint();
        VaultService rotatedService = serviceWithKey("second");

        SafeStoredCard rotated = rotatedService.rotate(clientId, enrolled.token());
        assertThat(rotated).isEqualTo(enrolled);
        assertThat(stored.encryptedData().keyId()).isEqualTo("second");
        assertThat(stored.encryptedData().ciphertext()).isNotEqualTo(originalCiphertext);
        assertThat(stored.fingerprint()).isEqualTo(originalFingerprint);
        assertThatThrownBy(() -> rotatedService.resolve(clientId, enrolled.token())).hasMessage("STORED_CARD_NOT_CONFIRMED");
        rotatedService.confirm(clientId, enrolled.token());
        assertThat(rotatedService.resolve(clientId, enrolled.token()).pan()).isEqualTo(PAN);
        rotatedService.rotate(clientId, enrolled.token());
        assertThat(events).filteredOn(event -> event.action() == VaultAuditAction.ROTATED).singleElement()
                .satisfies(event -> {
                    assertThat(event.previousKeyId()).isEqualTo("first");
                    assertThat(event.activeKeyId()).isEqualTo("second");
                });
    }

    @Test
    void invalidInputFailsBeforeLockingOrPersisting() {
        assertThatThrownBy(() -> service.enroll(clientId, holderId, "4111111111111112", EXPIRY, CardPurpose.BOTH))
                .hasMessage("INVALID_CARD_NUMBER");
        assertThatThrownBy(() -> service.enroll(null, holderId, PAN, EXPIRY, CardPurpose.BOTH))
                .hasMessage("INVALID_CARD_SCOPE");
        assertThatThrownBy(() -> service.browse(clientId, holderId, 101, 0)).hasMessage("INVALID_CARD_PAGE");
        verify(repository, never()).lockOwner(any(), any());
        verify(repository, never()).save(any());
        assertThat(events).isEmpty();
    }

    @Test
    void bankRenewalRetiresTheOldTokenAndRegistersTheReplacementWithItsNewExpiry() {
        SafeStoredCard original = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH, "client:reader");
        service.confirm(clientId, original.token(), "bank:processor");
        SafeStoredCard replacement = service.renew(clientId, original.token(), PAN, EXPIRY.plusYears(3),
                CardPurpose.BOTH, "bank:processor");

        assertThat(replacement.token()).isNotEqualTo(original.token());
        assertThat(replacement.expiry()).isEqualTo(EXPIRY.plusYears(3));
        assertThat(replacement.state()).isEqualTo(CardState.REGISTERED);
        assertThat(service.inspect(clientId, original.token()).state()).isEqualTo(CardState.REVOKED);
        assertThatThrownBy(() -> service.resolve(clientId, original.token())).hasMessage("STORED_CARD_REVOKED");
        assertThatThrownBy(() -> service.resolve(clientId, replacement.token())).hasMessage("STORED_CARD_NOT_CONFIRMED");
        service.confirm(clientId, replacement.token());
        assertThat(service.resolve(clientId, replacement.token()).pan()).isEqualTo(PAN);
        assertThat(events).filteredOn(event -> event.action() == VaultAuditAction.RENEWED).singleElement()
                .satisfies(event -> {
                    assertThat(event.actor()).isEqualTo("bank:processor");
                    assertThat(event.relatedToken()).isEqualTo(original.token());
                    assertThat(event.token()).isEqualTo(replacement.token());
                });
    }

    @Test
    void aRevokedPanCanBeEnrolledAgainWithoutResurrectingItsPreviousToken() {
        SafeStoredCard original = service.enroll(clientId, holderId, PAN, EXPIRY, CardPurpose.BOTH);
        service.revoke(clientId, original.token());
        SafeStoredCard replacement = service.enroll(clientId, holderId, PAN, EXPIRY.plusYears(1), CardPurpose.BOTH);
        assertThat(replacement.token()).isNotEqualTo(original.token());
        assertThat(service.inspect(clientId, original.token()).state()).isEqualTo(CardState.REVOKED);
        service.confirm(clientId, replacement.token());
        assertThat(service.resolve(clientId, replacement.token()).expiry()).isEqualTo(EXPIRY.plusYears(1));
    }

    @Test
    void debitCardsCannotBeResolvedAfterTheirExpiryMonth() {
        YearMonth currentExpiry = YearMonth.of(2026, 10);
        SafeStoredCard enrolled = service.enroll(clientId, holderId, PAN, currentExpiry, CardPurpose.BOTH);
        service.confirm(clientId, enrolled.token());
        Clock later = Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC);
        VaultService laterService = new VaultService(repository, new AesGcmVaultCipher(
                new VaultProperties(Map.of("first", key(1), "second", key(2)), "first", key(3))), audit, later);
        laterService.auditEvents(mock(ua.obs.cards.audit.ServiceAudit.class));

        assertThatThrownBy(() -> laterService.resolve(clientId, enrolled.token()))
                .isInstanceOfSatisfying(CardProblem.class, problem -> assertThat(problem.httpStatus()).isEqualTo(409))
                .hasMessage("STORED_CARD_EXPIRED");
        assertThat(events).extracting(VaultAuditEvent::action)
                .containsExactly(VaultAuditAction.TOKENIZED, VaultAuditAction.CONFIRMED);
    }

    private VaultService serviceWithKey(String activeKeyId) {
        VaultProperties properties = new VaultProperties(Map.of("first", key(1), "second", key(2)),
                activeKeyId, key(3));
        VaultService service = new VaultService(repository, new AesGcmVaultCipher(properties), audit, clock);
        service.auditEvents(mock(ua.obs.cards.audit.ServiceAudit.class));
        return service;
    }

    private String key(int value) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
