package ua.obs.cards.application.vault;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** A missing interval means review only. Zero must be explicitly chosen. */
@ConfigurationProperties("cards.retention")
public record VaultRetentionPolicy(UUID policyId, boolean erasureEnabled, Integer revokedDays, Integer expiredDays) {
    public VaultRetentionPolicy {
        if (new UUID(0, 0).equals(policyId)) throw new IllegalArgumentException("A nil UUID cannot identify a retention policy");
        if (revokedDays != null && revokedDays < 0 || expiredDays != null && expiredDays < 0)
            throw new IllegalArgumentException("Vault retention days must be non-negative");
        if (erasureEnabled && (policyId == null || revokedDays == null && expiredDays == null))
            throw new IllegalArgumentException("Vault erasure requires an approved policy ID and at least one interval");
    }

    public record Item(UUID token, long version, String reason, Instant eligibleAt, boolean due) {}

    Item assess(VaultRetentionStore.Entry entry, Instant now) {
        String reason;
        Instant eligibleAt = null;
        if (entry.revokedAt() != null) {
            reason = "REVOKED";
            if (revokedDays != null) eligibleAt = entry.revokedAt().plus(revokedDays, ChronoUnit.DAYS);
        } else if (!entry.expiry().isBefore(YearMonth.from(now.atZone(ZoneOffset.UTC)))) {
            reason = "CURRENT";
        } else if (!entry.purpose().requiresCurrentExpiry()) {
            // An expired CREDIT-only token may still be used to credit its holder.
            reason = "EXPIRED_CREDIT";
        } else {
            reason = "EXPIRED";
            if (expiredDays != null) eligibleAt = entry.expiry().plusMonths(1).atDay(1)
                    .atStartOfDay(ZoneOffset.UTC).toInstant().plus(expiredDays, ChronoUnit.DAYS);
        }
        return new Item(entry.token(), entry.version(), reason, eligibleAt, eligibleAt != null && !now.isBefore(eligibleAt));
    }
}
