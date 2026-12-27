package ua.obs.cards.infrastructure.persistence;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.stereotype.Component;
import ua.obs.cards.application.port.PageCipher;
import ua.obs.cards.application.port.PageCursor;
import ua.obs.cards.domain.CardProblem;

@Component
public final class AesPageCipher implements PageCipher {
    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public AesPageCipher(WorkflowKeys keys) {
        key = keys.pageKey();
    }

    @Override
    public String encrypt(String binding, UUID after, Instant expiresAt) {
        byte[] data = ByteBuffer.allocate(24).putLong(after.getMostSignificantBits())
                .putLong(after.getLeastSignificantBits()).putLong(expiresAt.getEpochSecond()).array();
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, nonce, binding).doFinal(data);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce).put(encrypted).array());
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Workflow page encryption is unavailable");
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    @Override
    public PageCursor decrypt(String binding, String token) {
        byte[] plaintext = null;
        try {
            if (token.length() > 100) {
                throw new IllegalArgumentException();
            }
            byte[] raw = Base64.getUrlDecoder().decode(token);
            if (raw.length != 52) {
                throw new IllegalArgumentException();
            }
            plaintext = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(raw, 12), binding).doFinal(raw, 12, raw.length - 12);
            ByteBuffer data = ByteBuffer.wrap(plaintext);
            UUID id = new UUID(data.getLong(), data.getLong());
            return new PageCursor(id, Instant.ofEpochSecond(data.getLong()));
        } catch (GeneralSecurityException | RuntimeException exception) {
            throw new CardProblem(400, "INVALID_PAGE_TOKEN");
        } finally {
            if (plaintext != null) {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }

    private Cipher cipher(int mode, byte[] nonce, String binding) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(("card-page-v1:" + binding).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
