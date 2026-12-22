package com.projectplanner.auth;

import com.projectplanner.auth.AuthDtos.TwoFactorSetup;
import com.projectplanner.auth.AuthDtos.TwoFactorState;
import com.projectplanner.common.ApiException;
import com.projectplanner.common.SecretBox;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The second step of signing in: a code from an authenticator app ({@link Totp}) or a
 * recovery code, on top of the password.
 * <p>
 * Every check of a password or a code here is counted by {@link LoginLimits} before it is
 * made. The code itself is checked with the account's row locked, and what the code allows is
 * done in the same transaction, so of two requests with the same code only one gets through.
 * The methods must not be called in a transaction: the limits write the same row in
 * transactions of their own.
 */
@ApplicationScoped
public class TwoFactor {

    private static final String ISSUER = "project-planner";
    private static final int SECRET_BYTES = 20;
    private static final Pattern APP_CODE = Pattern.compile("\\d{" + Totp.DIGITS + "}");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretBox box;
    private final PasswordHasher hasher;
    private final LoginLimits limits;
    private final TwoFactorChallenges challenges;
    private final Clock clock;

    public TwoFactor(JwtKeys keys, PasswordHasher hasher, LoginLimits limits, TwoFactorChallenges challenges, Clock clock) {
        this.box = new SecretBox(keys.key().getEncoded(), "two-factor secrets");
        this.hasher = hasher;
        this.limits = limits;
        this.challenges = challenges;
        this.clock = clock;
    }

    /** An account that was just turned on, as it is now, and its recovery codes. */
    public record TurnedOn(User user, List<String> recoveryCodes) {
    }

    public TwoFactorState state(User user) {
        return user.totpEnabledAt == null ? new TwoFactorState(false, null, 0)
                : new TwoFactorState(true, user.totpEnabledAt, RecoveryCode.left(user.id));
    }

    /** The refusal of a right password that a code has to follow, with the challenge to send it with. */
    ApiException required(User user, Instant now) {
        return new ApiException(401, "two_factor_required", "Enter the code from your authenticator app")
                .challenge(challenges.issue(user, now));
    }

    /** The user a challenge and a code sign in. */
    User signIn(String challenge, String code, String address) {
        Instant now = clock.instant();
        TwoFactorChallenges.Challenge given = challenges.read(challenge, now).orElseThrow(TwoFactor::challengeExpired);
        User user = User.findById(given.userId());
        if (user == null || user.tokenVersion != given.tokenVersion() || user.totpEnabledAt == null) {
            throw challengeExpired();
        }
        LoginLimits.Claim claim = limits.claim(user, address, now);
        return withCode(user, code, claim, now, () -> {
            User locked = locked(user, TwoFactor::challengeExpired);
            if (locked.totpEnabledAt == null) {
                throw challengeExpired();
            }
            return locked;
        }, () -> new ApiException(401, "invalid_code", "That code is not right, or was used already"), locked -> locked);
    }

    /** Makes a secret that waits for its first code. Making another one throws it away. */
    TwoFactorSetup setUp(User user, String password, String address) {
        requireOff(user);
        Instant now = clock.instant();
        checkPassword(user, password, address, now);
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        String secret = Base32.encode(bytes);
        QuarkusTransaction.requiringNew().run(() -> {
            User locked = locked(user, TwoFactor::sessionEnded);
            requireOff(locked);
            locked.totpSecret = box.seal(secret);
            locked.totpLastStep = null;
            // Left over when it was turned off in the database, as the README says.
            RecoveryCode.delete("userId", locked.id);
        });
        limits.succeeded(user, address, now);
        return new TwoFactorSetup(secret, uri(user.email, secret));
    }

    /** Turns it on with the first code, and ends every session that was started before and every API token. */
    TurnedOn turnOn(User user, String password, String code, String address) {
        requireOff(user);
        Instant now = clock.instant();
        LoginLimits.Claim claim = checkPassword(user, password, address, now);
        return withCode(user, code, claim, now, () -> {
            User locked = locked(user, TwoFactor::sessionEnded);
            requireOff(locked);
            if (locked.totpSecret == null) {
                throw ApiException.conflict("two_factor_not_set_up", "Start again: there is no key waiting for a code");
            }
            return locked;
        }, TwoFactor::wrongCode, locked -> {
            locked.totpEnabledAt = now;
            // Under the lock and freshly read, so nobody else's count is lost.
            locked.tokenVersion++;
            // Somebody who got in before may have made one, and it would go on without a code.
            ApiToken.revokeAll(locked.id);
            return new TurnedOn(locked, RecoveryCode.replaceAll(locked.id));
        });
    }

    void turnOff(User user, String password, String code, String address) {
        confirmed(user, password, code, address, locked -> {
            locked.totpSecret = null;
            locked.totpEnabledAt = null;
            locked.totpLastStep = null;
            RecoveryCode.delete("userId", locked.id);
            return locked;
        });
    }

    List<String> newRecoveryCodes(User user, String password, String code, String address) {
        return confirmed(user, password, code, address, locked -> RecoveryCode.replaceAll(locked.id));
    }

    private <T> T confirmed(User user, String password, String code, String address, Function<User, T> then) {
        requireOn(user);
        Instant now = clock.instant();
        LoginLimits.Claim claim = checkPassword(user, password, address, now);
        return withCode(user, code, claim, now, () -> {
            User locked = locked(user, TwoFactor::sessionEnded);
            requireOn(locked);
            return locked;
        }, TwoFactor::wrongCode, then);
    }

    /**
     * Does {@code then} when the code is right, in the transaction that uses the code up, with
     * the row that {@code lock} locked or refused. A wrong code stays counted. An app code is
     * counted for the whole account as well, since there are few enough of them to try from
     * many addresses. A recovery code is not, so that somebody trying app codes never keeps
     * out the owner, who has one.
     */
    private <T> T withCode(User user, String code, LoginLimits.Claim pair, Instant now, Supplier<User> lock,
                           Supplier<ApiException> wrong, Function<User, T> then) {
        LoginLimits.Claim claim = isAppCode(code) ? limits.claimCode(pair, now) : pair;
        T result;
        try {
            result = QuarkusTransaction.requiringNew().call(() -> {
                User locked = lock.get();
                boolean right = isAppCode(code) ? appCodeRight(locked, code, now) : RecoveryCode.use(locked.id, code, now);
                return right ? then.apply(locked) : null;
            });
        } catch (ApiException e) {
            // The code was not looked at, or what it was for was refused.
            limits.release(claim);
            throw e;
        }
        if (result == null) {
            limits.failed(user, claim.address(), now);
            throw wrong.get();
        }
        limits.succeeded(user, claim.address(), now);
        return result;
    }

    /** Whether the code is right for the secret of the account, whose row has to be locked. If so it is used up. */
    private boolean appCodeRight(User locked, String code, Instant now) {
        OptionalLong step = Totp.match(secretOf(locked), spaceless(code), now, locked.totpLastStep);
        step.ifPresent(used -> locked.totpLastStep = used);
        return step.isPresent();
    }

    private byte[] secretOf(User user) {
        try {
            return Base32.decode(box.open(user.totpSecret));
        } catch (IllegalArgumentException e) {
            // JWT_SECRET is not the one it was sealed with.
            throw ApiException.conflict("two_factor_key_lost",
                    "The server can no longer check codes from your app. Use a recovery code, then turn two-factor sign-in off and on again.");
        }
    }

    /** Counts a try and checks the password. The claim is what the check of a code goes on with. */
    private LoginLimits.Claim checkPassword(User user, String password, String address, Instant now) {
        LoginLimits.Claim claim = limits.claim(user, address, now);
        if (!hasher.matches(password, user.passwordHash)) {
            limits.failed(user, address, now);
            throw ApiException.badRequest("wrong_password", "Your password is incorrect");
        }
        return claim;
    }

    /** The account's row, locked and read again. {@code stale} when its sessions were ended since {@code seen}. */
    private static User locked(User seen, Supplier<ApiException> stale) {
        User user = User.findById(seen.id, LockModeType.PESSIMISTIC_WRITE);
        if (user == null || user.tokenVersion != seen.tokenVersion) {
            throw stale.get();
        }
        return user;
    }

    private static void requireOff(User user) {
        if (user.totpEnabledAt != null) {
            throw ApiException.conflict("two_factor_on", "Two-factor sign-in is already on");
        }
    }

    private static void requireOn(User user) {
        if (user.totpEnabledAt == null) {
            throw ApiException.conflict("two_factor_off", "Two-factor sign-in is not on");
        }
    }

    private static boolean isAppCode(String code) {
        return APP_CODE.matcher(spaceless(code)).matches();
    }

    /** Apps show a code as "123 456". */
    private static String spaceless(String code) {
        return code.replaceAll("\\s", "");
    }

    private static ApiException wrongCode() {
        return ApiException.badRequest("wrong_code", "That code is not right, or was used already. Wait for the next one.");
    }

    private static ApiException challengeExpired() {
        return new ApiException(401, "challenge_expired", "That took too long. Enter your password again.");
    }

    private static ApiException sessionEnded() {
        return ApiException.unauthorized("Your account was changed at the same moment. Sign in again.");
    }

    /** What the QR code holds. The parameters left out are the ones every app assumes. */
    static String uri(String email, String secret) {
        return "otpauth://totp/" + ISSUER + ":" + URLEncoder.encode(email, StandardCharsets.UTF_8).replace("+", "%20")
                + "?secret=" + secret + "&issuer=" + ISSUER;
    }
}
