package ua.obs.cards.infrastructure.persistence;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.port.WorkflowLocks;

@Component
public class JdbcWorkflowLocks implements WorkflowLocks {
    private final CardAuditRows rows;

    JdbcWorkflowLocks(CardAuditRows rows) {
        this.rows = rows;
    }

    @Override
    public void lockReplay(UUID clientId, String actor, String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((clientId + ":" + actor + ":" + idempotencyKey).getBytes(StandardCharsets.UTF_8));
            long lockId = ByteBuffer.wrap(digest).getLong();
            rows.lock(lockId);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Workflow replay digest is unavailable");
        }
    }

    @Override
    public void audit(UUID cardId, UUID commandId, String actor, String event, Instant occurredAt) {
        rows.save(new CardAuditRows.Row(null, cardId, commandId, actor, event, occurredAt));
    }
}
