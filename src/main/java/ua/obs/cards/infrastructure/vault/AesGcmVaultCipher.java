package ua.obs.cards.infrastructure.vault;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import ua.obs.cards.application.vault.ResolvedCard;
import ua.obs.cards.application.vault.VaultCipher;
import ua.obs.cards.domain.CardProblem;
import ua.obs.cards.domain.vault.CardDetails;
import ua.obs.cards.domain.vault.CardPurpose;
import ua.obs.cards.domain.vault.EncryptedCardData;

public final class AesGcmVaultCipher implements VaultCipher {
    private static final int NONCE_BYTES = 12;
    private static final int AUTHENTICATION_BITS = 128;
    private final Map<String, SecretKey> encryptionKeys;
    private final SecretKey fingerprintKey;
    private final String activeKeyId;
    private final SecureRandom random;

    public AesGcmVaultCipher(VaultProperties properties) {
        if (properties == null || properties.encryptionKeys().isEmpty()
                || properties.activeKeyId() == null
                || !properties.encryptionKeys().containsKey(properties.activeKeyId())) {
            throw configurationFailure();
        }
        byte[] fingerprintBytes = decode(properties.fingerprintKey());
        Map<String, SecretKey> keys = new HashMap<>();
        try {
            if (fingerprintBytes.length < 32) {
                throw configurationFailure();
            }
            for (Map.Entry<String, String> entry : properties.encryptionKeys().entrySet()) {
                if (!entry.getKey().matches("[A-Za-z0-9._-]{1,64}")) {
                    throw configurationFailure();
                }
                byte[] keyBytes = decode(entry.getValue());
                try {
                    if (keyBytes.length != 32 || MessageDigest.isEqual(keyBytes, fingerprintBytes)) {
                        throw configurationFailure();
                    }
                    for (SecretKey existing : keys.values()) {
                        byte[] existingBytes = existing.getEncoded();
                        try {
                            if (MessageDigest.isEqual(keyBytes, existingBytes)) {
                                throw configurationFailure();
                            }
                        } finally {
                            Arrays.fill(existingBytes, (byte) 0);
                        }
                    }
                    keys.put(entry.getKey(), new SecretKeySpec(keyBytes, "AES"));
                } finally {
                    Arrays.fill(keyBytes, (byte) 0);
                }
            }
            this.fingerprintKey = new SecretKeySpec(fingerprintBytes, "HmacSHA256");
        } finally {
            Arrays.fill(fingerprintBytes, (byte) 0);
        }
        this.encryptionKeys = Map.copyOf(keys);
        this.activeKeyId = properties.activeKeyId();
        this.random = new SecureRandom();
    }

    @Override
    public String fingerprint(UUID clientId, UUID holderId, String pan) {
        byte[] panBytes = pan.getBytes(StandardCharsets.US_ASCII);
        byte[] input = ByteBuffer.allocate(32 + panBytes.length)
                .putLong(clientId.getMostSignificantBits()).putLong(clientId.getLeastSignificantBits())
                .putLong(holderId.getMostSignificantBits()).putLong(holderId.getLeastSignificantBits())
                .put(panBytes).array();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(fingerprintKey);
            return HexFormat.of().formatHex(mac.doFinal(input));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Card vault cryptographic operation failed");
        } finally {
            Arrays.fill(panBytes, (byte) 0);
            Arrays.fill(input, (byte) 0);
        }
    }

    @Override
    public EncryptedCardData encrypt(UUID token, UUID clientId, UUID holderId, String pan, YearMonth expiry) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] plaintext = (pan + "|" + expiry).getBytes(StandardCharsets.US_ASCII);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, encryptionKeys.get(activeKeyId),
                    new GCMParameterSpec(AUTHENTICATION_BITS, nonce));
            cipher.updateAAD(associatedData(token, clientId, holderId));
            return new EncryptedCardData(activeKeyId, nonce, cipher.doFinal(plaintext));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Card vault cryptographic operation failed");
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override
    public ResolvedCard decrypt(UUID token, UUID clientId, UUID holderId, EncryptedCardData encryptedData) {
        SecretKey key = encryptionKeys.get(encryptedData.keyId());
        if (key == null || encryptedData.nonce().length != NONCE_BYTES) {
            throw integrityFailure();
        }
        byte[] plaintext = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(AUTHENTICATION_BITS, encryptedData.nonce()));
            cipher.updateAAD(associatedData(token, clientId, holderId));
            plaintext = cipher.doFinal(encryptedData.ciphertext());
            String payload = new String(plaintext, StandardCharsets.US_ASCII);
            int separator = payload.indexOf('|');
            if (separator < 0) {
                throw integrityFailure();
            }
            String pan = payload.substring(0, separator);
            YearMonth expiry = YearMonth.parse(payload.substring(separator + 1));
            CardDetails.validate(pan, expiry, CardPurpose.CREDIT, YearMonth.of(2000, 1));
            return new ResolvedCard(pan, expiry);
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw integrityFailure();
        } finally {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    @Override
    public String activeKeyId() {
        return activeKeyId;
    }

    private byte[] associatedData(UUID token, UUID clientId, UUID holderId) {
        return ByteBuffer.allocate(48)
                .putLong(token.getMostSignificantBits()).putLong(token.getLeastSignificantBits())
                .putLong(clientId.getMostSignificantBits()).putLong(clientId.getLeastSignificantBits())
                .putLong(holderId.getMostSignificantBits()).putLong(holderId.getLeastSignificantBits())
                .array();
    }

    private static byte[] decode(String encoded) {
        try {
            if (encoded == null || encoded.isBlank()) {
                throw configurationFailure();
            }
            return Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException exception) {
            throw configurationFailure();
        }
    }

    private static IllegalStateException configurationFailure() {
        return new IllegalStateException("Card vault requires distinct Base64 keys, 256-bit encryption keys, "
                + "a fingerprint key of at least 256 bits, and an available active key ID");
    }

    private static CardProblem integrityFailure() {
        return new CardProblem(500, "STORED_CARD_INTEGRITY_FAILURE");
    }
}
