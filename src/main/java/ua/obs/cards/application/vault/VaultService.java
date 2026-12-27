package ua.obs.cards.application.vault;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.CardDetails;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.EncryptedCardData;
import ua.obs.cards.domain.vault.StoredCard;
import ua.obs.cards.domain.vault.VaultAudit;
import ua.obs.cards.domain.vault.VaultAuditAction;
import ua.obs.cards.domain.vault.VaultAuditEvent;
import ua.obs.cards.domain.vault.VaultRepository;

@Service
public class VaultService {
    private ua.obs.cards.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired
    public void auditEvents(ua.obs.cards.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }

    private final VaultRepository repository;
    private final VaultCipher cipher;
    private final VaultAudit audit;
    private final Clock clock;

    public VaultService(VaultRepository repository, VaultCipher cipher, VaultAudit audit, Clock clock) {
        this.repository = repository;
        this.cipher = cipher;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_TOKENIZED", operation="CREATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard enroll(UUID clientId, UUID holderId, String pan, YearMonth expiry,
            CardPurpose purpose) {
        return enroll(clientId, holderId, pan, expiry, purpose, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_TOKENIZED", operation="CREATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard enroll(UUID clientId, UUID holderId, String pan, YearMonth expiry,
            CardPurpose purpose, String actor) {
        requireScope(clientId, holderId);
        requireActor(actor);
        CardDetails.validate(pan, expiry, purpose, YearMonth.now(clock));
        String fingerprint = cipher.fingerprint(clientId, holderId, pan);
        repository.lockOwner(clientId, holderId);
        StoredCard existing = repository.findByFingerprint(clientId, holderId, fingerprint).orElse(null);
        if (existing != null) {
            existing.requireMatchingDetails(expiry, purpose);
            record(existing, VaultAuditAction.DUPLICATE_ENROLLMENT, null, actor, null);
            return SafeStoredCard.from(existing);
        }
        UUID token = UUID.randomUUID();
        EncryptedCardData encryptedData = cipher.encrypt(token, clientId, holderId, pan, expiry);
        StoredCard card = StoredCard.register(token, clientId, holderId, fingerprint, CardDetails.mask(pan),
                expiry, purpose, encryptedData, clock.instant());
        repository.save(card);
        record(card, VaultAuditAction.TOKENIZED, null, actor, null);
        return SafeStoredCard.from(card);
    }

    @Transactional(readOnly = true)
    public SafeStoredCard inspect(UUID clientId, UUID token) {
        requireScope(clientId, token);
        StoredCard card = repository.find(clientId, token)
                .orElseThrow(() -> new CardProblem(404, "STORED_CARD_NOT_FOUND"));
        return SafeStoredCard.from(card);
    }

    @Transactional(readOnly = true)
    public List<SafeStoredCard> browse(UUID clientId, UUID holderId, int size, int page) {
        requireScope(clientId, holderId);
        if (size < 1 || size > 100 || page < 0 || page > 100_000) {
            throw new CardProblem(400, "INVALID_CARD_PAGE");
        }
        return repository.browse(clientId, holderId, size, page).stream().map(SafeStoredCard::from).toList();
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_CONFIRMED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard confirm(UUID clientId, UUID token) {
        return confirm(clientId, token, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_CONFIRMED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard confirm(UUID clientId, UUID token, String actor) {
        requireActor(actor);
        StoredCard card = lock(clientId, token);
        if (card.confirm(clock.instant())) {
            repository.save(card);
            record(card, VaultAuditAction.CONFIRMED, null, actor, null);
        }
        return SafeStoredCard.from(card);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_REVOKED", operation="CANCEL", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard revoke(UUID clientId, UUID token) {
        return revoke(clientId, token, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_REVOKED", operation="CANCEL", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard revoke(UUID clientId, UUID token, String actor) {
        requireActor(actor);
        StoredCard card = lock(clientId, token);
        if (card.revoke(clock.instant())) {
            repository.save(card);
            record(card, VaultAuditAction.REVOKED, null, actor, null);
        }
        return SafeStoredCard.from(card);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_RESOLVED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public ResolvedCard resolve(UUID clientId, UUID token) {
        return resolve(clientId, token, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_RESOLVED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public ResolvedCard resolve(UUID clientId, UUID token, String actor) {
        requireActor(actor);
        StoredCard card = lock(clientId, token);
        card.requireUsableAt(YearMonth.now(clock));
        ResolvedCard resolved = cipher.decrypt(card.token(), card.clientId(), card.holderId(),
                card.encryptedData());
        if (!resolved.expiry().equals(card.expiry())) {
            throw new CardProblem(500, "STORED_CARD_INTEGRITY_FAILURE");
        }
        record(card, VaultAuditAction.RESOLVED, null, actor, null);
        return resolved;
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_ROTATED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard rotate(UUID clientId, UUID token) {
        return rotate(clientId, token, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_ROTATED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard rotate(UUID clientId, UUID token, String actor) {
        requireActor(actor);
        StoredCard card = lock(clientId, token);
        card.requireAvailable();
        if (card.encryptedData().keyId().equals(cipher.activeKeyId())) {
            return SafeStoredCard.from(card);
        }
        ResolvedCard resolved = cipher.decrypt(card.token(), card.clientId(), card.holderId(),
                card.encryptedData());
        if (!resolved.expiry().equals(card.expiry())) {
            throw new CardProblem(500, "STORED_CARD_INTEGRITY_FAILURE");
        }
        String previousKeyId = card.encryptedData().keyId();
        EncryptedCardData replacement = cipher.encrypt(card.token(), card.clientId(), card.holderId(),
                resolved.pan(), resolved.expiry());
        card.replaceEncryption(replacement, clock.instant());
        repository.save(card);
        record(card, VaultAuditAction.ROTATED, previousKeyId, actor, null);
        return SafeStoredCard.from(card);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_RENEWED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard renew(UUID clientId, UUID previousToken, String pan, YearMonth expiry,
            CardPurpose purpose) {
        return renew(clientId, previousToken, pan, expiry, purpose, "system");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_VAULT_RENEWED", operation="UPDATE", resourceType="CARD_VAULT_ENTRY", clientIndex=0)
    public SafeStoredCard renew(UUID clientId, UUID previousToken, String pan, YearMonth expiry,
            CardPurpose purpose, String actor) {
        requireScope(clientId, previousToken);
        requireActor(actor);
        CardDetails.validate(pan, expiry, purpose, YearMonth.now(clock));
        UUID holderId = repository.holderOf(clientId, previousToken)
                .orElseThrow(() -> new CardProblem(404, "STORED_CARD_NOT_FOUND"));
        repository.lockOwner(clientId, holderId);
        StoredCard previous = lock(clientId, previousToken);
        if (previous.revoke(clock.instant())) {
            repository.save(previous);
            record(previous, VaultAuditAction.REVOKED, null, actor, null);
        }
        SafeStoredCard replacement = enroll(clientId, previous.holderId(), pan, expiry, purpose, actor);
        StoredCard replacementCard = lock(clientId, replacement.token());
        record(replacementCard, VaultAuditAction.RENEWED, null, actor, previousToken);
        return replacement;
    }

    private StoredCard lock(UUID clientId, UUID token) {
        requireScope(clientId, token);
        return repository.findForUpdate(clientId, token)
                .orElseThrow(() -> new CardProblem(404, "STORED_CARD_NOT_FOUND"));
    }

    private void requireScope(UUID clientId, UUID subjectId) {
        if (clientId == null || subjectId == null) {
            throw new CardProblem(400, "INVALID_CARD_SCOPE");
        }
    }

    private void requireActor(String actor) {
        if (actor == null || actor.isBlank() || actor.length() > 255
                || actor.chars().anyMatch(Character::isISOControl)) {
            throw new CardProblem(400, "INVALID_CARD_ACTOR");
        }
    }

    private void record(StoredCard card, VaultAuditAction action, String previousKeyId, String actor,
            UUID relatedToken) {
        Instant occurredAt = clock.instant();
        audit.append(new VaultAuditEvent(UUID.randomUUID(), card.clientId(), card.holderId(), card.token(),
                action, occurredAt, previousKeyId, card.encryptedData().keyId(), actor, relatedToken));
        if (action != VaultAuditAction.DUPLICATE_ENROLLMENT) auditEvents.success(auditEvents.caller(actor,card.clientId()),"CARD_VAULT_"+action.name(),action==VaultAuditAction.TOKENIZED?"CREATE":action==VaultAuditAction.REVOKED?"CANCEL":"UPDATE","CARD_VAULT_ENTRY",card.token(),null);
    }
}
