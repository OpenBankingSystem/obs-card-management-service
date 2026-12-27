package ua.obs.cards.infrastructure.persistence;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "card", schema = "cards")
public class CardEntity {
    @Id
    private UUID id;
    private UUID clientId;
    private UUID holderId;
    private UUID accountId;
    @Column(name = "provider_code", nullable = false, length = 32)
    private String providerCode;
    @Column(name = "bank_card_id", length = 128)
    private String bankCardId;
    private String state;
    private UUID pendingCommand;
    private long revision;
    @Column(name = "snapshot_json", nullable = false, columnDefinition = "text")
    private String snapshotJson;
    private Instant createdAt;
    private Instant updatedAt;
    protected CardEntity() { }
    public CardEntity(UUID id) { this.id = id; }
    public UUID id() { return id; }
    public UUID clientId() { return clientId; }
    public void clientId(UUID value) { clientId = value; }
    public UUID holderId() { return holderId; }
    public void holderId(UUID value) { holderId = value; }
    public UUID accountId() { return accountId; }
    public void accountId(UUID value) { accountId = value; }
    public String providerCode() { return providerCode; }
    public void providerCode(String value) { providerCode = value; }
    public String bankCardId() { return bankCardId; }
    public void bankCardId(String value) { bankCardId = value; }
    public String state() { return state; }
    public void state(String value) { state = value; }
    public UUID pendingCommand() { return pendingCommand; }
    public void pendingCommand(UUID value) { pendingCommand = value; }
    public long revision() { return revision; }
    public void revision(long value) { revision = value; }
    public String snapshotJson() { return snapshotJson; }
    public void snapshotJson(String value) { snapshotJson = value; }
    public Instant createdAt() { return createdAt; }
    public void createdAt(Instant value) { createdAt = value; }
    public Instant updatedAt() { return updatedAt; }
    public void updatedAt(Instant value) { updatedAt = value; }
}
