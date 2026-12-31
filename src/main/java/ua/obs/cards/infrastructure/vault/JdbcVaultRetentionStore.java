package ua.obs.cards.infrastructure.vault;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import ua.obs.cards.application.vault.VaultRetentionStore;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.CardPurpose;

@Repository
public class JdbcVaultRetentionStore implements VaultRetentionStore {
    private static final String SELECT = """
            SELECT token, holder_id, version, purpose, expiry_month, revoked_at, encryption_key_id, erased_at
            FROM cards.vault_card WHERE client_id = ?
            """;
    private final JdbcTemplate jdbc;

    public JdbcVaultRetentionStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public List<Entry> review(UUID clientId, YearMonth month, UUID after, int limit) {
        return jdbc.query(SELECT + """
                AND erased_at IS NULL AND (state = 'REVOKED' OR expiry_month < ?)
                AND (CAST(? AS UUID) IS NULL OR token > ?) ORDER BY token LIMIT ?
                """, JdbcVaultRetentionStore::entry, clientId, month.toString(), after, after, limit);
    }

    @Override
    public Optional<Entry> lock(UUID clientId, UUID token) {
        return jdbc.query(SELECT + "AND token = ? FOR UPDATE", JdbcVaultRetentionStore::entry, clientId, token)
                .stream().findFirst();
    }

    @Override
    public void erase(UUID clientId, Entry entry, UUID policyId, String reason, Instant now) {
        Timestamp at = Timestamp.from(now);
        int changed = jdbc.update("""
                UPDATE cards.vault_card SET state = 'REVOKED', revoked_at = coalesce(revoked_at, ?),
                  erased_at = ?, erasure_policy_id = ?, erasure_reason = ?, updated_at = ?, version = version + 1,
                  encrypted_card_data = NULL, encryption_nonce = NULL, encryption_key_id = NULL,
                  pan_fingerprint = NULL, masked_pan = NULL, expiry_month = NULL
                WHERE client_id = ? AND token = ? AND version = ? AND erased_at IS NULL
                """, at, at, policyId, reason, at, clientId, entry.token(), entry.version());
        if (changed != 1) throw new CardProblem(409, "VAULT_REVIEW_STALE");
    }

    private static Entry entry(ResultSet row, int index) throws SQLException {
        String expiry = row.getString("expiry_month");
        Timestamp revoked = row.getTimestamp("revoked_at");
        Timestamp erased = row.getTimestamp("erased_at");
        return new Entry(row.getObject("token", UUID.class), row.getObject("holder_id", UUID.class),
                row.getLong("version"), CardPurpose.valueOf(row.getString("purpose")),
                expiry == null ? null : YearMonth.parse(expiry), revoked == null ? null : revoked.toInstant(),
                row.getString("encryption_key_id"), erased == null ? null : erased.toInstant());
    }
}
