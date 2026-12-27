package ua.obs.cards.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "card_command", schema = "cards", uniqueConstraints = @UniqueConstraint(columnNames = {"client_id", "actor", "idempotency_key"}))
public class CardCommandEntity {
    @Id
    private UUID id;
    private UUID cardId;
    private UUID clientId;
    @Column(length = 256, nullable = false)
    private String actor;
    @Column(length = 128, nullable = false)
    private String idempotencyKey;
    @Column(length = 64)
    private String fingerprint;
    private String action;
    @Column(columnDefinition = "text", nullable = false)
    private String mutationJson;
    @Column(columnDefinition = "text", nullable = false)
    private String instructionJson;
    private String status;
    @Column(length = 128)
    private String requestId;
    @Column(length = 64)
    private String rejectionCode;
    private int attempts;
    private Instant nextAttempt;
    private UUID leaseId;
    private Instant leaseUntil;
    @Column(length = 64)
    private String receiptFingerprint;
    private Instant createdAt;
    private Instant updatedAt;
    protected CardCommandEntity() { }
    public CardCommandEntity(UUID id) { this.id = id; }
    public UUID id() { return id; }
    public UUID cardId() { return cardId; }
    public void cardId(UUID value) { cardId = value; }
    public UUID clientId() { return clientId; }
    public void clientId(UUID value) { clientId = value; }
    public String actor() { return actor; }
    public void actor(String value) { actor = value; }
    public String idempotencyKey() { return idempotencyKey; }
    public void idempotencyKey(String value) { idempotencyKey = value; }
    public String fingerprint() { return fingerprint; }
    public void fingerprint(String value) { fingerprint = value; }
    public String action() { return action; }
    public void action(String value) { action = value; }
    public String mutationJson() { return mutationJson; }
    public void mutationJson(String value) { mutationJson = value; }
    public String instructionJson() { return instructionJson; }
    public void instructionJson(String value) { instructionJson = value; }
    public String status() { return status; }
    public void status(String value) { status = value; }
    public String requestId() { return requestId; }
    public void requestId(String value) { requestId = value; }
    public String rejectionCode() { return rejectionCode; }
    public void rejectionCode(String value) { rejectionCode = value; }
    public int attempts() { return attempts; }
    public void attempts(int value) { attempts = value; }
    public Instant nextAttempt() { return nextAttempt; }
    public void nextAttempt(Instant value) { nextAttempt = value; }
    public UUID leaseId() { return leaseId; }
    public void leaseId(UUID value) { leaseId = value; }
    public Instant leaseUntil() { return leaseUntil; }
    public void leaseUntil(Instant value) { leaseUntil = value; }
    public String receiptFingerprint() { return receiptFingerprint; }
    public void receiptFingerprint(String value) { receiptFingerprint = value; }
    public Instant createdAt() { return createdAt; }
    public void createdAt(Instant value) { createdAt = value; }
    public Instant updatedAt() { return updatedAt; }
    public void updatedAt(Instant value) { updatedAt = value; }
}
