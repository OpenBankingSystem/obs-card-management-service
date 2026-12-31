package ua.obs.cards.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.cards.application.access.AccountDirectory;
import ua.obs.cards.application.access.AccountReference;
import ua.obs.cards.application.bank.BankInstruction;
import ua.obs.cards.application.port.CardCommand;
import ua.obs.cards.application.port.CardStore;
import ua.obs.cards.application.port.CommandStore;
import ua.obs.cards.application.port.WorkflowLocks;
import ua.obs.cards.application.port.WorkflowSerialization;
import ua.obs.cards.audit.AuditContext;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.card.*;

@Service
public class CardRegistry {
    private ua.obs.cards.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired
    public void auditEvents(ua.obs.cards.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }

    private final CardStore cards;
    private final CommandStore commands;
    private final WorkflowSerialization codec;
    private final AccountDirectory accounts;
    private final WorkflowLocks locks;
    private final Clock clock;

    public CardRegistry(CardStore cards, CommandStore commands, WorkflowSerialization codec,
                        AccountDirectory accounts, WorkflowLocks locks, Clock clock) {
        this.cards = cards; this.commands = commands; this.codec = codec;
        this.accounts = accounts; this.locks = locks; this.clock = clock;
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_ISSUE_REQUESTED", operation="CREATE", resourceType="CARD", clientIndex=0, callerIndex=1)
    public AcceptedCommand order(UUID clientId, String actor, String key, IssuanceDetails details) {
        String fingerprint = digest(codec.write(details));
        CardCommand previous = replay(clientId, actor, key, fingerprint);
        if (previous != null) return accepted(previous);
        AccountReference account = accounts.requireIssuable(clientId, details.accountId(), details.providerCode());
        Instant now = clock.instant();
        UUID cardId = Identifiers.next(now);
        Card card = Card.order(cardId, clientId, details, account.bankAccountId(), account.currencyCode(), now);
        return enqueue(card, actor, key, fingerprint, 0, CardMutation.issuance(), now);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_CHANGE_REQUESTED", operation="UPDATE", resourceType="CARD", clientIndex=0, resourceIndex=1, callerIndex=2)
    public AcceptedCommand requestChange(UUID clientId, UUID cardId, String actor, String key,
                                         long expectedRevision, CardMutation mutation) {
        if (mutation.action() == CardAction.ISSUE) throw new CardProblem(400, "USE_ISSUANCE_ENDPOINT");
        String fingerprint = digest(codec.write(new MutationFingerprint(cardId, expectedRevision, mutation)));
        CardCommand previous = replay(clientId, actor, key, fingerprint);
        if (previous != null) return accepted(previous);
        CardSnapshot snapshot = cards.lock(clientId, cardId).orElseThrow(() -> new CardProblem(404, "CARD_NOT_FOUND"));
        Card card = Card.restore(snapshot);
        return enqueue(card, actor, key, fingerprint, expectedRevision, mutation, clock.instant());
    }

    @Transactional(readOnly = true)
    public CardSnapshot inspect(UUID clientId, UUID cardId) {
        return cards.find(clientId, cardId).orElseThrow(() -> new CardProblem(404, "CARD_NOT_FOUND"));
    }

    @Transactional(readOnly = true)
    public List<CardSnapshot> browse(UUID clientId, UUID holderId, UUID after, int size) {
        if (size < 1 || size > 100) throw new CardProblem(400, "INVALID_PAGE_SIZE");
        return cards.browse(clientId, holderId, after, size);
    }

    @Transactional(readOnly = true)
    public CommandView progress(UUID clientId, UUID cardId, UUID commandId) {
        return view(commands.progress(clientId, cardId, commandId)
                .orElseThrow(() -> new CardProblem(404, "COMMAND_NOT_FOUND")));
    }

    private AcceptedCommand enqueue(Card card, String actor, String key, String fingerprint,
                                    long expectedRevision, CardMutation mutation, Instant now) {
        UUID commandId = Identifiers.next(now);
        card.reserve(commandId, expectedRevision, mutation, now);
        CardSnapshot snapshot = card.snapshot();
        cards.save(snapshot);
        BankInstruction instruction = new BankInstruction(commandId, snapshot.id(), snapshot.clientId(), snapshot.holderId(),
                snapshot.accountId(), snapshot.providerCode(), snapshot.bankAccountId(), snapshot.productCode(), snapshot.form().name(),
                snapshot.holderName(), snapshot.bankCardId(), mutation.action().name(), mutation.reason(),
                mutation.action() == CardAction.ISSUE || mutation.action() == CardAction.REPLACE ? snapshot.controls() : mutation.controls(),
                mutation.limits(), mutation.wallet());
        CardCommand command = new CardCommand(commandId);
        command.cardId(snapshot.id()); command.clientId(snapshot.clientId()); command.actor(actor); command.idempotencyKey(key);
        command.fingerprint(fingerprint); command.action(mutation.action().name()); command.mutationJson(codec.write(mutation));
        command.instructionJson(codec.write(instruction)); command.status("QUEUED"); command.nextAttempt(now);
        command.createdAt(now); command.updatedAt(now);
        commands.save(command);
        audit(command, actor, "REQUESTED", now);
        return new AcceptedCommand(snapshot, view(command));
    }

    private CardCommand replay(UUID clientId, String actor, String key, String fingerprint) {
        if (clientId == null || actor == null || actor.isBlank() || actor.length() > 256 || key == null
                || !key.matches("[A-Za-z0-9_.:-]{1,128}")) throw new CardProblem(400, "INVALID_IDEMPOTENCY_KEY");
        locks.lockReplay(clientId, actor, key);
        CardCommand previous = commands.replay(clientId, actor, key).orElse(null);
        if (previous != null && !previous.fingerprint().equals(fingerprint)) throw new CardProblem(409, "IDEMPOTENCY_CONFLICT");
        return previous;
    }

    private AcceptedCommand accepted(CardCommand command) {
        return new AcceptedCommand(inspect(command.clientId(), command.cardId()), view(command));
    }

    public void audit(CardCommand command, String actor, String event, Instant now) {
        locks.audit(command.cardId(), command.id(), actor, event, now);
        {
            String operation=command.action().equals("ISSUE")?"CREATE":command.action().equals("CLOSE")||command.action().equals("REMOVE_WALLET")?"CANCEL":"UPDATE";
            AuditContext context=auditEvents.caller(actor,command.clientId());
            Long revision=cards.find(command.clientId(),command.cardId()).map(CardSnapshot::revision).orElse(null);
            auditEvents.outcome(context,"CARD_"+command.action()+"_"+event,operation,"CARD",command.cardId(),revision,event.equals("REJECTED")||event.equals("RETRY")?"FAILED":"SUCCESS",event.equals("REJECTED")?command.rejectionCode():event.equals("RETRY")?"BANK_RETRY":null);
        }
    }

    public static CommandView view(CardCommand value) {
        return new CommandView(value.id(), value.cardId(), CardAction.valueOf(value.action()), value.status(),
                value.requestId(), value.rejectionCode(), value.attempts(), value.createdAt(), value.updatedAt());
    }
    private static String digest(String value) { return HexFormat.of().formatHex(hexDigest(value)); }
    private static byte[] hexDigest(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private record MutationFingerprint(UUID cardId, long expectedRevision, CardMutation mutation) { }
}
