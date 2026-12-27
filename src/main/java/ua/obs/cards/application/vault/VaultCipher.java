package ua.obs.cards.application.vault;

import java.time.YearMonth;
import java.util.UUID;
import ua.obs.cards.domain.vault.EncryptedCardData;

public interface VaultCipher {
    String fingerprint(UUID clientId, UUID holderId, String pan);

    EncryptedCardData encrypt(UUID token, UUID clientId, UUID holderId, String pan, YearMonth expiry);

    ResolvedCard decrypt(UUID token, UUID clientId, UUID holderId, EncryptedCardData encryptedData);

    String activeKeyId();
}
