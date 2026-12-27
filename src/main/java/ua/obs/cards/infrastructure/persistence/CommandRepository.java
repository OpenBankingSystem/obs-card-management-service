package ua.obs.cards.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CommandRepository extends JpaRepository<CardCommandEntity, UUID> {
    Optional<CardCommandEntity> findByClientIdAndActorAndIdempotencyKey(UUID clientId, String actor, String key);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CardCommandEntity c where c.id=:id and c.clientId=:clientId")
    Optional<CardCommandEntity> lock(UUID id, UUID clientId);
    Optional<CardCommandEntity> findByIdAndCardIdAndClientId(UUID id, UUID cardId, UUID clientId);
    // Locks the earliest due command row; rows other workers hold are skipped.
    @Query(value = """
            select id from cards.card_command where status not in ('SUCCEEDED','REJECTED')
              and next_attempt <= :now and (lease_until is null or lease_until <= :now)
            order by next_attempt,id limit 1 for update skip locked
            """, nativeQuery = true)
    List<UUID> claimDue(Instant now);
}
