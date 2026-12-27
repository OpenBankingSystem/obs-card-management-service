package ua.obs.cards.application;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;

public final class Identifiers {
    private static final SecureRandom RANDOM = new SecureRandom();
    private Identifiers() { }
    public static UUID next(Instant now) {
        long high = ((now.toEpochMilli() & 0xffffffffffffL) << 16) | 0x7000L | (RANDOM.nextInt(4096));
        long low = (RANDOM.nextLong() & 0x3fffffffffffffffL) | 0x8000000000000000L;
        return new UUID(high, low);
    }
}
