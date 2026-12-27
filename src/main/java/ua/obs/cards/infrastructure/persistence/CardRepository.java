package ua.obs.cards.infrastructure.persistence;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface CardRepository extends JpaRepository<CardEntity, UUID> {
    Optional<CardEntity> findByIdAndClientId(UUID id, UUID clientId);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from CardEntity c where c.id=:id and c.clientId=:clientId")
    Optional<CardEntity> lock(UUID id, UUID clientId);
    @Query("select c from CardEntity c where c.clientId=:clientId and (:holderId is null or c.holderId=:holderId) and (:after is null or c.id>:after) order by c.id")
    List<CardEntity> page(UUID clientId, UUID holderId, UUID after, Pageable pageable);
}
