package com.projectplanner.auth;

import jakarta.enterprise.context.ApplicationScoped;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a right password answers with when the account asks for a code too: proof that the
 * password was right, good for {@link #TTL} and only for sending the code. It is no JWT, and
 * is signed with a key of its own derived from JWT_SECRET, so nothing that takes a login
 * token takes it, and no login token or mailed link passes for one. It carries the version of
 * the account, so a new password ends it as it ends the sessions.
 */
@ApplicationScoped
public class TwoFactorChallenges {

    static final Duration TTL = Duration.ofMinutes(5);
    private static final Pattern PAYLOAD = Pattern.compile("two-factor:(\\d{1,18}):(\\d{1,9}):(\\d{1,12})");

    private final SecretKeySpec key;

    public TwoFactorChallenges(JwtKeys keys) {
        this.key = new SecretKeySpec(mac(new SecretKeySpec(keys.key().getEncoded(), "HmacSHA256"),
                "project-planner two-factor challenges"), "HmacSHA256");
    }

    record Challenge(long userId, int tokenVersion) {
    }

    String issue(User user, Instant now) {
        String payload = "two-factor:" + user.id + ":" + user.tokenVersion + ":" + now.plus(TTL).getEpochSecond();
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        return base64.encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + base64.encodeToString(mac(key, payload));
    }

    /** Whose it is, when this server made it and it has not expired. */
    Optional<Challenge> read(String challenge, Instant now) {
        int dot = challenge.indexOf('.');
        if (dot <= 0) {
            return Optional.empty();
        }
        try {
            Base64.Decoder base64 = Base64.getUrlDecoder();
            String payload = new String(base64.decode(challenge.substring(0, dot)), StandardCharsets.UTF_8);
            Matcher matcher = PAYLOAD.matcher(payload);
            if (!MessageDigest.isEqual(base64.decode(challenge.substring(dot + 1)), mac(key, payload))
                    || !matcher.matches() || Long.parseLong(matcher.group(3)) <= now.getEpochSecond()) {
                return Optional.empty();
            }
            return Optional.of(new Challenge(Long.parseLong(matcher.group(1)), Integer.parseInt(matcher.group(2))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static byte[] mac(SecretKeySpec key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
