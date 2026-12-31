package ua.obs.cards.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ua.obs.cards.infrastructure.vault.VaultProperties;

class WorkflowKeysTest {
    private final VaultProperties vault = new VaultProperties(
            Map.of("current", key(1), "previous", key(2)), "current", key(3));

    @Test
    void rejectsMissingMalformedShortOrReusedKeysIncludingOldVaultVersions() {
        for (String candidate : List.of("", "invalid!", "AQ==", key(1), key(2), key(3), key(4),
                key(1).replace("=", ""))) {
            assertThatThrownBy(() -> new WorkflowKeys(candidate, key(4), vault))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> new WorkflowKeys(key(4), candidate, vault))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void verifiesLegacyReceiptsWithoutUsingVaultKeysForNewReceipts() {
        String legacy = "cc19738bb9c20bc160ce7b5b8f5a7aa7373055dc1bcf053a6760f9d03c626533";
        HmacReceiptFingerprint receipts = new HmacReceiptFingerprint(new WorkflowKeys(key(4), key(5), vault), vault);
        assertThat(receipts.matches("example", legacy)).isTrue();
        assertThat(receipts.matches("different", legacy)).isFalse();
        String stored = receipts.fingerprint("example");
        assertThat(stored).startsWith("v2.").hasSizeLessThanOrEqualTo(64);
        assertThat(receipts.matches("example", stored)).isTrue();
        assertThat(receipts.matches("different", stored)).isFalse();
        assertThat(receipts.matches("example", null)).isFalse();
        assertThat(receipts.matches("example", "v2." + legacy)).isFalse();
        HmacReceiptFingerprint other = new HmacReceiptFingerprint(new WorkflowKeys(key(4), key(6), vault), vault);
        assertThat(other.matches("example", stored)).isFalse();
        assertThat(other.matches("example", legacy)).isTrue();
        VaultProperties rotated = new VaultProperties(Map.of("next", key(7)), "next", key(8));
        HmacReceiptFingerprint isolated = new HmacReceiptFingerprint(new WorkflowKeys(key(6), key(5), rotated), rotated);
        assertThat(isolated.matches("example", stored)).isTrue();
        assertThat(isolated.matches("example", legacy)).isFalse();
    }

    private static String key(int value) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) value);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
