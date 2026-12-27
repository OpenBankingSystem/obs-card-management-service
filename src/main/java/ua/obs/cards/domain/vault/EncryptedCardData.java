package ua.obs.cards.domain.vault;

import java.util.Arrays;
import java.util.Objects;

public final class EncryptedCardData {
    private final String keyId;
    private final byte[] nonce;
    private final byte[] ciphertext;

    public EncryptedCardData(String keyId, byte[] nonce, byte[] ciphertext) {
        this.keyId = Objects.requireNonNull(keyId);
        this.nonce = Objects.requireNonNull(nonce).clone();
        this.ciphertext = Objects.requireNonNull(ciphertext).clone();
    }

    public String keyId() {
        return keyId;
    }

    public byte[] nonce() {
        return nonce.clone();
    }

    public byte[] ciphertext() {
        return ciphertext.clone();
    }

    @Override
    public String toString() {
        return "EncryptedCardData[keyId=" + keyId + ", data=REDACTED]";
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof EncryptedCardData data)) {
            return false;
        }
        return keyId.equals(data.keyId)
                && Arrays.equals(nonce, data.nonce)
                && Arrays.equals(ciphertext, data.ciphertext);
    }

    @Override
    public int hashCode() {
        return Objects.hash(keyId, Arrays.hashCode(nonce), Arrays.hashCode(ciphertext));
    }
}
