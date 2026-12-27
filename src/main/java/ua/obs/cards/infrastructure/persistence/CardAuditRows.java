package ua.obs.cards.infrastructure.persistence;

import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.relational.core.mapping.Table;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;

/** Spring Data JDBC repository of the append-only {@code cards.card_audit} trail and the workflow replay lock. */
interface CardAuditRows extends CrudRepository<CardAuditRows.Row, Long> {
    @Table(schema = "cards", value = "card_audit")
    record Row(@Id Long id, UUID cardId, UUID commandId, String actor, String event, Instant occurredAt) { }

    @Query("select count(*) from pg_advisory_xact_lock(:lock)")
    long lock(@Param("lock") long lock);
}
