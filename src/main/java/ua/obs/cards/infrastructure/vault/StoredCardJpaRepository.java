package ua.obs.cards.infrastructure.vault;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface StoredCardJpaRepository extends JpaRepository<StoredCardEntity, UUID> {
    @Query("""
            select card from StoredCardEntity card
            where card.clientId = :clientId and card.holderId = :holderId and card.fingerprint = :fingerprint
              and card.state <> ua.obs.cards.domain.vault.CardState.REVOKED
            """)
    Optional<StoredCardEntity> findActiveByFingerprint(@Param("clientId") UUID clientId,
            @Param("holderId") UUID holderId, @Param("fingerprint") String fingerprint);

    Optional<StoredCardEntity> findByClientIdAndToken(UUID clientId, UUID token);

    @Query("select card.holderId from StoredCardEntity card where card.clientId = :clientId and card.token = :token")
    Optional<UUID> holderOf(@Param("clientId") UUID clientId, @Param("token") UUID token);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select card from StoredCardEntity card where card.clientId = :clientId and card.token = :token")
    Optional<StoredCardEntity> findLocked(@Param("clientId") UUID clientId, @Param("token") UUID token);

    List<StoredCardEntity> findByClientIdAndHolderIdOrderByCreatedAtDescTokenDesc(UUID clientId,
            UUID holderId, Pageable pageable);
}
