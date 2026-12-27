package ua.obs.cards.infrastructure.vault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ua.obs.cards.application.vault.ResolvedCard;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.EncryptedCardData;

class AesGcmVaultCipherTest {
    private static final String PAN = "4111111111111111";
    private static final YearMonth EXPIRY = YearMonth.of(2029, 12);
    private final UUID token = UUID.randomUUID();
    private final UUID clientId = UUID.randomUUID();
    private final UUID holderId = UUID.randomUUID();
    private final AesGcmVaultCipher cipher = new AesGcmVaultCipher(properties("first"));

    @Test
    void encryptsWithIndependentNoncesAndOnlyReturnsPlaintextFromExplicitDecryption() {
        EncryptedCardData first = cipher.encrypt(token, clientId, holderId, PAN, EXPIRY);
        EncryptedCardData second = cipher.encrypt(token, clientId, holderId, PAN, EXPIRY);
        ResolvedCard resolved = cipher.decrypt(token, clientId, holderId, first);

        assertThat(first.nonce()).hasSize(12).isNotEqualTo(second.nonce());
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
        assertThat(new String(first.ciphertext(), StandardCharsets.US_ASCII)).doesNotContain(PAN);
        assertThat(resolved.pan()).isEqualTo(PAN);
        assertThat(resolved.expiry()).isEqualTo(EXPIRY);
        assertThat(resolved.toString()).doesNotContain(PAN, EXPIRY.toString());
        assertThat(first.toString()).doesNotContain(PAN);
    }

    @Test
    void rejectsCiphertextChangesAndSubstitutionAcrossTokenClientOrHolder() {
        EncryptedCardData encrypted = cipher.encrypt(token, clientId, holderId, PAN, EXPIRY);
        byte[] changed = encrypted.ciphertext();
        changed[0] ^= 1;
        EncryptedCardData tampered = new EncryptedCardData(encrypted.keyId(), encrypted.nonce(), changed);

        assertIntegrityFailure(() -> cipher.decrypt(token, clientId, holderId, tampered));
        assertIntegrityFailure(() -> cipher.decrypt(UUID.randomUUID(), clientId, holderId, encrypted));
        assertIntegrityFailure(() -> cipher.decrypt(token, UUID.randomUUID(), holderId, encrypted));
        assertIntegrityFailure(() -> cipher.decrypt(token, clientId, UUID.randomUUID(), encrypted));
    }

    @Test
    void fingerprintsAreDeterministicOwnerScopedAndIndependentOfEncryptionRotation() {
        String fingerprint = cipher.fingerprint(clientId, holderId, PAN);
        AesGcmVaultCipher rotated = new AesGcmVaultCipher(properties("second"));

        assertThat(fingerprint).hasSize(64).doesNotContain(PAN);
        assertThat(cipher.fingerprint(clientId, holderId, PAN)).isEqualTo(fingerprint);
        assertThat(cipher.fingerprint(UUID.randomUUID(), holderId, PAN)).isNotEqualTo(fingerprint);
        assertThat(cipher.fingerprint(clientId, UUID.randomUUID(), PAN)).isNotEqualTo(fingerprint);
        assertThat(rotated.fingerprint(clientId, holderId, PAN)).isEqualTo(fingerprint);
        EncryptedCardData encrypted = cipher.encrypt(token, clientId, holderId, PAN, EXPIRY);
        assertThat(rotated.decrypt(token, clientId, holderId, encrypted).pan()).isEqualTo(PAN);
        assertThat(rotated.encrypt(token, clientId, holderId, PAN, EXPIRY).keyId()).isEqualTo("second");
    }

    @Test
    void startupRejectsMissingWeakReusedAndMalformedKeysWithoutPrintingThem() {
        assertBadProperties(new VaultProperties(Map.of(), null, null));
        assertBadProperties(new VaultProperties(Map.of("first", key(32, 1)), "missing", key(32, 3)));
        assertBadProperties(new VaultProperties(Map.of("first", key(16, 1)), "first", key(32, 3)));
        assertBadProperties(new VaultProperties(Map.of("first", key(32, 1)), "first", key(16, 3)));
        assertBadProperties(new VaultProperties(Map.of("first", key(32, 1)), "first", key(32, 1)));
        assertBadProperties(new VaultProperties(Map.of("first", key(32, 1), "second", key(32, 1)),
                "first", key(32, 3)));
        assertBadProperties(new VaultProperties(Map.of("first", "invalid-base64"), "first", key(32, 3)));
        assertBadProperties(new VaultProperties(Map.of("unsafe key id", key(32, 1)),
                "unsafe key id", key(32, 3)));
        assertThat(properties("first").toString()).doesNotContain(key(32, 1), key(32, 2), key(32, 3));
    }

    @Test
    void ciphertextArraysCannotBeChangedThroughConstructorOrAccessors() {
        byte[] nonce = new byte[12];
        byte[] ciphertext = new byte[36];
        EncryptedCardData encrypted = new EncryptedCardData("first", nonce, ciphertext);
        nonce[0] = 1;
        ciphertext[0] = 1;
        encrypted.nonce()[1] = 1;
        encrypted.ciphertext()[1] = 1;
        assertThat(encrypted.nonce()).containsOnly((byte) 0);
        assertThat(encrypted.ciphertext()).containsOnly((byte) 0);
    }

    private void assertIntegrityFailure(ThrowingOperation operation) {
        assertThatThrownBy(operation::run).isInstanceOf(CardProblem.class)
                .hasMessage("STORED_CARD_INTEGRITY_FAILURE").hasMessageNotContaining(PAN);
    }

    private void assertBadProperties(VaultProperties properties) {
        assertThatThrownBy(() -> new AesGcmVaultCipher(properties)).isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(key(32, 1)).hasMessageNotContaining(key(32, 3))
                .hasMessageNotContaining("invalid-base64");
    }

    static VaultProperties properties(String activeKeyId) {
        return new VaultProperties(Map.of("first", key(32, 1), "second", key(32, 2)),
                activeKeyId, key(32, 3));
    }

    static String key(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @FunctionalInterface
    private interface ThrowingOperation {
        void run();
    }
}
