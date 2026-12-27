package ua.obs.cards.application;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ua.obs.cards.application.bank.*;
import ua.obs.cards.application.port.CardCommand;
import ua.obs.cards.application.port.CardStore;
import ua.obs.cards.application.port.CommandStore;
import ua.obs.cards.application.port.ReceiptFingerprint;
import ua.obs.cards.application.port.WorkflowSerialization;
import ua.obs.cards.application.vault.SafeStoredCard;
import ua.obs.cards.application.vault.VaultService;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.card.*;
import ua.obs.cards.domain.vault.CardDetails;
import ua.obs.cards.domain.vault.CardPurpose;

@Service
public class BankCommandLedger {
    private ua.obs.cards.audit.ServiceAudit auditEvents;
    @org.springframework.beans.factory.annotation.Autowired
    public void auditEvents(ua.obs.cards.audit.ServiceAudit auditEvents) { this.auditEvents=auditEvents; }

    private final CommandStore commands;
    private final CardStore cards;
    private final WorkflowSerialization codec;
    private final CardRegistry registry;
    private final VaultService vault;
    private final Clock clock;
    private final ReceiptFingerprint fingerprints;
    private final PanPolicy panPolicy;

    public BankCommandLedger(CommandStore commands, CardStore cards, WorkflowSerialization codec,
                             CardRegistry registry, VaultService vault, Clock clock, ReceiptFingerprint fingerprints,
                             PanPolicy panPolicy) {
        this.commands = commands; this.cards = cards; this.codec = codec; this.registry = registry;
        this.vault = vault; this.clock = clock; this.fingerprints = fingerprints;
        this.panPolicy = panPolicy;
    }

    /** Claims one row; the remote call runs after this transaction has committed. */
    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_BANK_COMMAND_UPDATED", operation="UPDATE", resourceType="CARD_COMMAND",job="bank-dispatcher")
    public DispatchTask claim() {
        Instant now = clock.instant();
        CardCommand command = commands.claimDue(now).orElse(null);
        if (command == null) return null;
        UUID leaseId = UUID.randomUUID();
        command.leaseId(leaseId); command.leaseUntil(now.plusSeconds(180)); command.status("IN_FLIGHT");
        command.attempts(Math.min(Integer.MAX_VALUE - 1, command.attempts()) + 1); command.updatedAt(now);
        commands.save(command);
        registry.audit(command,"bank-dispatcher","DISPATCHED",now);
        return new DispatchTask(leaseId, codec.read(command.instructionJson(), BankInstruction.class), command.requestId() != null);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_BANK_COMMAND_UPDATED", operation="UPDATE", resourceType="CARD_COMMAND",job="bank-dispatcher")
    public void retry(DispatchTask task, String code) {
        CardCommand command = commands.lock(task.instruction().clientId(), task.instruction().commandId()).orElseThrow();
        if (!Objects.equals(task.leaseId(), command.leaseId()) || terminal(command)) return;
        Instant now = clock.instant();
        command.status("RETRY"); command.leaseId(null); command.leaseUntil(null); command.updatedAt(now);
        long delay = Math.min(300, 1L << Math.min(8, command.attempts()));
        command.nextAttempt(now.plusSeconds(delay));
        commands.save(command);
        registry.audit(command, "bank-dispatcher", "RETRY", now);
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_BANK_COMMAND_UPDATED", operation="UPDATE", resourceType="CARD_COMMAND",job="bank-dispatcher")
    public CommandView received(DispatchTask task, BankReceipt receipt) {
        CardCommand command = commands.lock(task.instruction().clientId(), task.instruction().commandId()).orElseThrow();
        if (!Objects.equals(task.leaseId(), command.leaseId()) || terminal(command)) return CardRegistry.view(command);
        return apply(command, receipt, "bank-dispatcher");
    }

    @Transactional
    @ua.obs.cards.audit.AuditAttempt(action="CARD_BANK_COMMAND_UPDATED", operation="UPDATE", resourceType="CARD_COMMAND", clientIndex=0, resourceIndex=1, callerIndex=2)
    public CommandView callback(UUID clientId, UUID commandId, String actor, BankReceipt receipt) {
        CardCommand command = commands.lock(clientId, commandId).orElseThrow(() -> new CardProblem(404, "COMMAND_NOT_FOUND"));
        validate(command, receipt);
        if (terminal(command)) {
            if (receipt.outcome().equals("PENDING")) return CardRegistry.view(command);
            if (!fingerprints.matches(codec.write(receipt), command.receiptFingerprint()))
                throw new CardProblem(409, "BANK_RESULT_CONFLICT");
            return CardRegistry.view(command);
        }
        return apply(command, receipt, actor);
    }

    private CommandView apply(CardCommand command, BankReceipt receipt, String actor) {
        validate(command, receipt);
        boolean awaitingAlready=command.status().equals("AWAITING_BANK");
        Instant now = clock.instant();
        command.requestId(receipt.requestId()); command.leaseId(null); command.leaseUntil(null); command.updatedAt(now);
        if (receipt.outcome().equals("PENDING")) {
            command.status("AWAITING_BANK"); command.nextAttempt(now.plusSeconds(30));
            commands.save(command);
            if (!awaitingAlready) registry.audit(command,actor,"AWAITING_BANK",now);
            return CardRegistry.view(command);
        }
        CardSnapshot snapshot = cards.lock(command.clientId(), command.cardId()).orElseThrow();
        Card card = Card.restore(snapshot);
        CardMutation mutation = codec.read(command.mutationJson(), CardMutation.class);
        if (receipt.outcome().equals("REJECTED")) {
            card.decline(command.id(), mutation.action(), now);
            command.status("REJECTED"); command.rejectionCode(receipt.rejectionCode());
        } else {
            CardSnapshot previous = card.snapshot();
            CardCompletion completion = completion(previous, mutation, receipt, actor);
            card.finish(command.id(), mutation, completion, now);
            if ((mutation.action() == CardAction.REPLACE || mutation.action() == CardAction.CLOSE) && previous.vaultToken() != null
                    && !previous.vaultToken().equals(card.snapshot().vaultToken())) vault.revoke(previous.clientId(), previous.vaultToken(), actor);
            if (mutation.action() == CardAction.CLOSE && previous.vaultToken() != null) vault.revoke(previous.clientId(), previous.vaultToken(), actor);
            command.status("SUCCEEDED");
        }
        cards.save(card.snapshot());
        command.receiptFingerprint(fingerprint(receipt));
        commands.save(command);
        registry.audit(command, actor, command.status(), now);
        return CardRegistry.view(command);
    }

    private CardCompletion completion(CardSnapshot card, CardMutation mutation, BankReceipt receipt, String actor) {
        BankCardData data = receipt.card();
        boolean issued = mutation.action() == CardAction.ISSUE || mutation.action() == CardAction.REPLACE;
        if (issued && data == null) throw new CardProblem(502, "MISSING_BANK_CARD_DATA");
        CardState state = null;
        if (data != null && data.state() != null) {
            try { state = CardState.valueOf(data.state()); }
            catch (IllegalArgumentException exception) { throw new CardProblem(502, "INVALID_BANK_CARD_STATE"); }
        }
        String mask = data == null ? null : data.maskedPan();
        UUID token = null;
        if (data != null && data.pan() != null) {
            if (!issued) throw new CardProblem(502, "UNEXPECTED_BANK_PAN");
            SafeStoredCard stored = mutation.action() == CardAction.REPLACE && card.vaultToken() != null
                    ? vault.renew(card.clientId(), card.vaultToken(), data.pan(), data.expiry(), CardPurpose.BOTH, actor)
                    : vault.enroll(card.clientId(), card.holderId(), data.pan(), data.expiry(), CardPurpose.BOTH, actor);
            vault.confirm(card.clientId(), stored.token(), actor);
            token = stored.token();
            String expectedMask = CardDetails.mask(data.pan());
            if (mask != null && !mask.endsWith(expectedMask.substring(expectedMask.length() - 4)))
                throw new CardProblem(502, "BANK_PAN_MASK_MISMATCH");
            mask = expectedMask;
        } else if (issued) {
            if (mask == null || !mask.matches("[0-9]{0,8}\\*{4,19}[0-9]{4}"))
                throw new CardProblem(502, "INVALID_BANK_PAN_MASK");
            mask = "************" + mask.substring(mask.length() - 4);
        }
        if (issued && (data.expiry() == null || data.expiry().isBefore(YearMonth.now(clock))))
            throw new CardProblem(502, "INVALID_BANK_CARD_EXPIRY");
        return new CardCompletion(data == null ? null : data.bankCardId(), state, mask,
                data == null ? null : data.expiry(), token, receipt.walletReference());
    }

    private void validate(CardCommand command, BankReceipt receipt) {
        if (receipt == null || !command.id().equals(receipt.commandId()) || receipt.outcome() == null
                || !Set.of("PENDING", "COMPLETED", "REJECTED").contains(receipt.outcome()) || receipt.requestId() == null
                || !receipt.requestId().matches("[A-Za-z0-9_.:-]{1,128}")) throw new CardProblem(400, "INVALID_BANK_RECEIPT");
        if (receipt.card() != null && receipt.card().pan() != null) {
            // Resolve the provider from the committed instruction, never from the callback.
            panPolicy.requireIssuer(codec.read(command.instructionJson(), BankInstruction.class).providerCode());
        }
        if (command.requestId() != null && !command.requestId().equals(receipt.requestId()))
            throw new CardProblem(409, "BANK_REQUEST_REFERENCE_MISMATCH");
        if (receipt.outcome().equals("REJECTED") && (receipt.rejectionCode() == null || !receipt.rejectionCode().matches("[A-Z][A-Z0-9_]{0,63}")))
            throw new CardProblem(400, "INVALID_BANK_REJECTION");
        if (!receipt.outcome().equals("REJECTED") && receipt.rejectionCode() != null
                || !receipt.outcome().equals("COMPLETED") && (receipt.card() != null || receipt.walletReference() != null))
            throw new CardProblem(400, "INVALID_BANK_RECEIPT_PAYLOAD");
    }

    private String fingerprint(BankReceipt receipt) {
        return fingerprints.fingerprint(codec.write(receipt));
    }
    private static boolean terminal(CardCommand command) {
        return command.status().equals("SUCCEEDED") || command.status().equals("REJECTED");
    }
}
