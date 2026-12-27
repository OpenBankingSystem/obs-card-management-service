package ua.obs.cards.infrastructure.persistence;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import ua.obs.cards.infrastructure.vault.VaultProperties;

/** Independent workflow secrets. No implicit fallback to any current or retired vault key. */
@Component
public final class WorkflowKeys {
    private final SecretKey pageKey;
    private final SecretKey receiptKey;

    public WorkflowKeys(@Value("${cards.workflow.page-encryption-key:}") String page,
                        @Value("${cards.workflow.receipt-fingerprint-key:}") String receipt,
                        VaultProperties vault) {
        byte[] pageBytes = decode(page);
        try {
            byte[] receiptBytes = decode(receipt);
            try {
                if (pageBytes.length != 32 || receiptBytes.length != 32
                        || MessageDigest.isEqual(pageBytes, receiptBytes)) {
                    throw invalid();
                }
                rejectReuse(vault.fingerprintKey(), pageBytes, receiptBytes);
                for (String stored : vault.encryptionKeys().values()) {
                    rejectReuse(stored, pageBytes, receiptBytes);
                }
                pageKey = new SecretKeySpec(pageBytes, "AES");
                receiptKey = new SecretKeySpec(receiptBytes, "HmacSHA256");
            } finally {
                Arrays.fill(receiptBytes, (byte) 0);
            }
        } finally {
            Arrays.fill(pageBytes, (byte) 0);
        }
    }

    SecretKey pageKey() { return pageKey; }
    SecretKey receiptKey() { return receiptKey; }

    private static byte[] decode(String encoded) {
        if (encoded == null || encoded.isBlank()) throw invalid();
        try {
            return Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException exception) {
            throw invalid();
        }
    }

    private static void rejectReuse(String stored, byte[] page, byte[] receipt) {
        byte[] vaultKey = decode(stored);
        try {
            if (MessageDigest.isEqual(page, vaultKey) || MessageDigest.isEqual(receipt, vaultKey)) {
                throw invalid();
            }
        } finally {
            Arrays.fill(vaultKey, (byte) 0);
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Cards requires two independent 32-byte Base64 workflow keys distinct from vault keys");
    }
}
