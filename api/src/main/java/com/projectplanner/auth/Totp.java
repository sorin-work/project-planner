package com.projectplanner.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Locale;
import java.util.OptionalLong;

/**
 * Time-based one-time passwords, RFC 6238, with what every authenticator app takes for
 * granted: SHA-1, six digits and steps of thirty seconds. SHA-1 is fine here: an HMAC does
 * not need a hash without collisions, and some apps ignore a request for another one.
 */
final class Totp {

    static final int DIGITS = 6;
    static final int STEP_SECONDS = 30;
    /** A phone's clock is rarely exact, and a code typed at the end of its time arrives in the next. */
    static final int TOLERANCE = 1;

    private Totp() {
    }

    static long step(Instant now) {
        return Math.floorDiv(now.getEpochSecond(), STEP_SECONDS);
    }

    static String code(byte[] secret, long step) {
        return code(secret, step, DIGITS);
    }

    /** With a number of digits of its own, because the test vectors of the RFC have eight. */
    static String code(byte[] secret, long step, int digits) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array());
            int offset = hash[hash.length - 1] & 0xf;
            int number = ByteBuffer.wrap(hash, offset, Integer.BYTES).getInt() & 0x7fffffff;
            return String.format(Locale.ROOT, "%0" + digits + "d", number % (long) Math.pow(10, digits));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The step {@code code} belongs to, among the one of {@code now} and {@link #TOLERANCE} on
     * either side. Steps up to {@code lastUsed} are left out: a code that got in does not get
     * in again, nor does one from before it. Every step is compared, in constant time.
     */
    static OptionalLong match(byte[] secret, String code, Instant now, Long lastUsed) {
        byte[] given = code.getBytes(StandardCharsets.UTF_8);
        long current = step(now);
        OptionalLong found = OptionalLong.empty();
        for (long step = current - TOLERANCE; step <= current + TOLERANCE; step++) {
            boolean equal = MessageDigest.isEqual(code(secret, step).getBytes(StandardCharsets.UTF_8), given);
            if (equal && (lastUsed == null || step > lastUsed)) {
                found = OptionalLong.of(step);
            }
        }
        return found;
    }
}
