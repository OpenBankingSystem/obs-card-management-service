package ua.obs.cards.application.vault;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.cards.domain.vault.CardPurpose;

class VaultRetentionPolicyTest {
    private static final UUID POLICY = UUID.randomUUID();
    private static final Instant END = Instant.parse("2026-03-01T00:00:00Z");

    private static VaultRetentionStore.Entry entry(CardPurpose purpose, Instant revoked) {
        return new VaultRetentionStore.Entry(UUID.randomUUID(), UUID.randomUUID(), 1, purpose,
                YearMonth.of(2026, 2), revoked, "key", null);
    }

    @Test void disabledByDefaultAndNeverInfersZeroDaysFromMissingConfiguration() {
        VaultRetentionPolicy policy = new VaultRetentionPolicy(null, false, null, null);
        assertThat(policy.assess(entry(CardPurpose.BOTH, END), END.plusSeconds(999999)).eligibleAt()).isNull();
        assertThat(policy.assess(entry(CardPurpose.BOTH, null), END.plusSeconds(999999)).due()).isFalse();
        VaultRetentionStore store = mock(VaultRetentionStore.class);
        VaultRetentionService service = new VaultRetentionService(store, null, policy, null, null, null);
        assertThatThrownBy(() -> service.erase(UUID.randomUUID(), UUID.randomUUID(),
                new VaultRetentionService.Approval(POLICY, 0L), "spiffe://test/eraser")).hasMessage("VAULT_ERASURE_DISABLED");
        verifyNoInteractions(store);
    }

    @Test void invalidOrUnidentifiedErasurePolicyCannotStart() {
        assertThatIllegalArgumentException().isThrownBy(() -> new VaultRetentionPolicy(null, true, 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new VaultRetentionPolicy(new UUID(0, 0), true, 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new VaultRetentionPolicy(POLICY, true, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new VaultRetentionPolicy(POLICY, false, -1, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new VaultRetentionPolicy(POLICY, true, 2, -1));
    }

    @Test void expiryStartsAtTheFollowingUtcMonthAndCreditOnlyRemainsReviewOnly() {
        VaultRetentionPolicy policy = new VaultRetentionPolicy(POLICY, true, null, 2);
        VaultRetentionStore.Entry debit = entry(CardPurpose.DEBIT, null);
        assertThat(policy.assess(debit, END.minusNanos(1)).reason()).isEqualTo("CURRENT");
        assertThat(policy.assess(debit, END).eligibleAt()).isEqualTo(END.plusSeconds(172800));
        assertThat(policy.assess(debit, END.plusSeconds(172800).minusNanos(1)).due()).isFalse();
        assertThat(policy.assess(debit, END.plusSeconds(172800)).due()).isTrue();
        VaultRetentionPolicy.Item credit = policy.assess(entry(CardPurpose.CREDIT, null), END.plusSeconds(172800));
        assertThat(credit.reason()).isEqualTo("EXPIRED_CREDIT");
        assertThat(credit.due()).isFalse();
        assertThat(policy.assess(entry(CardPurpose.BOTH, END), END.plusSeconds(172800)).due()).isFalse();
    }

    @Test void revocationUsesItsOwnGracePeriodEvenWhenTheCardAlreadyExpired() {
        VaultRetentionPolicy policy = new VaultRetentionPolicy(POLICY, true, 1, 0);
        VaultRetentionStore.Entry revoked = entry(CardPurpose.BOTH, END);
        assertThat(policy.assess(revoked, END).reason()).isEqualTo("REVOKED");
        assertThat(policy.assess(revoked, END.plusSeconds(86400).minusNanos(1)).due()).isFalse();
        assertThat(policy.assess(revoked, END.plusSeconds(86400)).due()).isTrue();
        assertThat(policy.assess(entry(CardPurpose.BOTH, null), END).due()).isTrue();
    }
}
