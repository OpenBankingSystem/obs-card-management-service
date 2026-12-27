package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class VaultOwnerId implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    @Column(name = "client_id", nullable = false)
    private UUID clientId;
    @Column(name = "holder_id", nullable = false)
    private UUID holderId;

    protected VaultOwnerId() {
    }

    VaultOwnerId(UUID clientId, UUID holderId) {
        this.clientId = clientId;
        this.holderId = holderId;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof VaultOwnerId owner)) {
            return false;
        }
        return Objects.equals(clientId, owner.clientId) && Objects.equals(holderId, owner.holderId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(clientId, holderId);
    }
}
