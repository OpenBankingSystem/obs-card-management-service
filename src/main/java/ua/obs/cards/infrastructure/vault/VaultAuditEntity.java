package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import ua.obs.cards.domain.vault.VaultAuditAction;
import ua.obs.cards.domain.vault.VaultAuditEvent;

@Entity
@Table(name = "vault_card_audit", schema = "cards")
public class VaultAuditEntity {
    @Id
    @Column(name = "event_id", nullable = false, updatable = false)
    private UUID eventId;
    @Column(name = "client_id", nullable = false, updatable = false)
    private UUID clientId;
    @Column(name = "holder_id", nullable = false, updatable = false)
    private UUID holderId;
    @Column(name = "token", nullable = false, updatable = false)
    private UUID token;
    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, updatable = false, length = 32)
    private VaultAuditAction action;
    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;
    @Column(name = "previous_key_id", updatable = false, length = 64)
    private String previousKeyId;
    @Column(name = "active_key_id", nullable = false, updatable = false, length = 64)
    private String activeKeyId;
    @Column(name = "actor", nullable = false, updatable = false, length = 255)
    private String actor;
    @Column(name = "related_token", updatable = false)
    private UUID relatedToken;

    protected VaultAuditEntity() {
    }

    static VaultAuditEntity from(VaultAuditEvent event) {
        VaultAuditEntity entity = new VaultAuditEntity();
        entity.eventId = event.eventId();
        entity.clientId = event.clientId();
        entity.holderId = event.holderId();
        entity.token = event.token();
        entity.action = event.action();
        entity.occurredAt = event.occurredAt();
        entity.previousKeyId = event.previousKeyId();
        entity.activeKeyId = event.activeKeyId();
        entity.actor = event.actor();
        entity.relatedToken = event.relatedToken();
        return entity;
    }
}
