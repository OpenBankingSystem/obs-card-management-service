package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface VaultOwnerJpaRepository extends JpaRepository<VaultOwnerEntity, VaultOwnerId> {
    @Modifying
    @Query(value = """
            INSERT INTO cards.vault_owner_lock (client_id, holder_id)
            VALUES (:clientId, :holderId)
            ON CONFLICT (client_id, holder_id) DO NOTHING
            """, nativeQuery = true)
    void ensureOwner(@Param("clientId") UUID clientId, @Param("holderId") UUID holderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select owner from VaultOwnerEntity owner where owner.id = :id")
    Optional<VaultOwnerEntity> lock(@Param("id") VaultOwnerId id);
}
