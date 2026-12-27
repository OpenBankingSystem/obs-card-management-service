package ua.obs.cards.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.port.ReceiptFingerprint;
import ua.obs.cards.infrastructure.vault.VaultProperties;

@Component
public final class HmacReceiptFingerprint implements ReceiptFingerprint {
    private final SecretKey key;
    private final SecretKey legacyVerificationKey;

    public HmacReceiptFingerprint(WorkflowKeys keys, VaultProperties properties) {
        this.key = keys.receiptKey();
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(properties.fingerprintKey());
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Workflow receipt fingerprint key is invalid");
        }
        try {
            if (bytes.length < 32) {
                throw new IllegalStateException("Workflow receipt fingerprint key must contain at least 256 bits");
            }
            legacyVerificationKey = new SecretKeySpec(bytes, "HmacSHA256");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    @Override
    public String fingerprint(String serializedReceipt) {
        // A version prefix and Base64url digest fit the existing varchar(64) column.
        return "v2." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(digest(key, "card-bank-receipt-v2:", serializedReceipt));
    }

    @Override
    public boolean matches(String serializedReceipt, String stored) {
        if (stored == null) return false;
        String expected;
        if (stored.startsWith("v2.")) {
            expected = fingerprint(serializedReceipt);
        } else if (stored.matches("[0-9a-f]{64}")) {
            expected = HexFormat.of().formatHex(digest(legacyVerificationKey, "card-bank-receipt-v1:", serializedReceipt));
        } else {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), stored.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] digest(SecretKey key, String prefix, String serializedReceipt) {
        byte[] payload = (prefix + serializedReceipt).getBytes(StandardCharsets.UTF_8);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Workflow receipt fingerprint is unavailable");
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }
}
