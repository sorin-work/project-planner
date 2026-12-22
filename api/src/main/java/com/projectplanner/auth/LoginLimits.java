package com.projectplanner.auth;

import com.projectplanner.common.ApiException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.PersistenceException;
import jakarta.transaction.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Brakes on guessing passwords, and the codes of two-factor sign-in.
 * <p>
 * The one that refuses is per account and client address: a few wrong passwords for an
 * account from one address pass, then each further try from that address for that account
 * waits, counted from the last wrong one: a second, then two, four and so on, up to
 * {@link #MAX_WAIT}. A try during the wait is refused with {@code 429 too_many_attempts}
 * before the password is looked at, so that the answer says nothing about it, and it does
 * not count: the wait never grows from trying again. Somebody trying passwords from one
 * place only slows down that place. The owner signing in from another address is never
 * held back by it, and a password reset clears it everywhere.
 * <p>
 * Two more counts never refuse anything, so that neither can keep anybody with the right
 * password out: wrong passwords for the account from every address together, and wrong
 * passwords from one address for every account. Past {@link #ACCOUNT_FREE} or
 * {@link #ADDRESS_FREE} of them, a new pair of account and address gets a single free try
 * instead of {@link #PAIR_FREE} before it waits. That slows down guessing from many
 * addresses at one account, and from one address at many accounts, while an office behind
 * one address, where somebody typed a wrong password, still signs in.
 * <p>
 * A try is counted as a failure of its pair before the password is checked, and taken back
 * when it was right. The count is moved on by an update that only matches the count it
 * read, so that of a burst of tries at the same moment only as many get through as the
 * limit lets through.
 * <p>
 * A code from an authenticator app is counted like a password, and once more: there are only
 * a million of them, so the free try each new address gets would be enough to find one from
 * many addresses. After {@link #CODES_FREE} wrong ones the whole account waits before the
 * next, from wherever it comes ({@link #claimCode}). Only somebody who has the right password
 * gets that far. The owner can still sign in with a recovery code, which cannot be guessed
 * and is not held back by it, and a new password keeps the other one from going on.
 * <p>
 * The pairs and the counts per account are in the database, so that they hold across a
 * restart and across copies of the API. The counts per address are in memory, like
 * {@link com.projectplanner.mail.ClientThrottle}, and a restart resets them. All of them
 * forget the failures after a quiet spell, so that a typo next month does not wait for one
 * from last year.
 */
@ApplicationScoped
public class LoginLimits {

    static final int PAIR_FREE = 5;
    static final int PRESSED_FREE = 1;
    static final int ACCOUNT_FREE = 20;
    static final int ADDRESS_FREE = 100;
    static final int CODES_FREE = 20;
    static final Duration FIRST_WAIT = Duration.ofSeconds(1);
    static final Duration MAX_WAIT = Duration.ofMinutes(5);
    static final Duration ACCOUNT_QUIET = Duration.ofDays(1);
    static final Duration ADDRESS_QUIET = Duration.ofHours(1);
    static final int MAX_CLIENTS = 10_000;
    static final int MAX_PAIRS = 1_000;
    private static final int CLAIM_ATTEMPTS = 3;

    /** The failures of one address and when the last one was. */
    record Tally(int failures, Instant last) {
    }

    /**
     * A try that was counted before it was looked at: what the count of its pair was before it,
     * and when it was counted. For an app code also what the count of the account's codes was.
     */
    public record Claim(long userId, String address, int failures, Instant last, Instant at, CodeCount codes) {
    }

    record CodeCount(int failures, Instant last) {
    }

    private final Clock clock;
    private final Map<String, Tally> addresses;

    @Inject
    public LoginLimits(Clock clock) {
        this(clock, MAX_CLIENTS);
    }

    LoginLimits(Clock clock, int maxClients) {
        this.clock = clock;
        // In order of use, so that the eldest entry is the address that tried least recently.
        this.addresses = new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Tally> eldest) {
                return size() > maxClients;
            }
        };
    }

    /** How long a try waits after {@code failures} wrong passwords in a row, when {@code free} pass. */
    static Duration waitAfter(int failures, int free) {
        if (failures < free) {
            return Duration.ZERO;
        }
        int doublings = Math.min(failures - free, 20);
        Duration wait = FIRST_WAIT.multipliedBy(1L << doublings);
        return wait.compareTo(MAX_WAIT) > 0 ? MAX_WAIT : wait;
    }

    /** The failures that still count at {@code now}: none once a quiet spell has passed since the last. */
    static int counted(int failures, Instant last, Instant now, Duration quiet) {
        return last == null || !now.isBefore(last.plus(quiet)) ? 0 : failures;
    }

    /** What is left of the wait at {@code now}, zero when a try may go ahead. */
    static Duration remaining(int failures, Instant last, Instant now, int free, Duration quiet) {
        Duration wait = waitAfter(counted(failures, last, now, quiet), free);
        if (wait.isZero()) {
            return Duration.ZERO;
        }
        Duration left = Duration.between(now, last.plus(wait));
        return left.isNegative() ? Duration.ZERO : left;
    }

    /** Whether the address has had more wrong passwords than it gets for free. */
    synchronized boolean addressPressed(String address, Instant now) {
        Tally tally = addresses.get(address);
        return tally != null && counted(tally.failures(), tally.last(), now, ADDRESS_QUIET) >= ADDRESS_FREE;
    }

    /** Counts a wrong password, or an unknown email, from {@code address}. */
    public synchronized void addressFailed(String address, Instant now) {
        Tally tally = addresses.get(address);
        int failures = tally == null ? 0 : counted(tally.failures(), tally.last(), now, ADDRESS_QUIET);
        addresses.put(address, new Tally(failures + 1, now));
    }

    /**
     * Counts a try of the account from {@code address} as a failure, or refuses it while that
     * pair waits. In transactions of their own, before the password is hashed, so that no row
     * is held while that takes its time.
     */
    public Claim claim(User user, String address, Instant now) {
        boolean pressed = counted(user.failedLogins, user.lastFailedLoginAt, now, ACCOUNT_QUIET) >= ACCOUNT_FREE
                || addressPressed(address, now);
        int free = pressed ? PRESSED_FREE : PAIR_FREE;
        // In whole milliseconds: the database keeps microseconds and may round up, which
        // would put the failure after the moment it happened.
        Instant at = now.truncatedTo(ChronoUnit.MILLIS);
        for (int attempt = 1; attempt <= CLAIM_ATTEMPTS; attempt++) {
            LoginFailure pair = QuarkusTransaction.requiringNew().call(() ->
                    LoginFailure.<LoginFailure>find("userId = ?1 and address = ?2", user.id, address).firstResult());
            int seen = pair == null ? 0 : pair.failures;
            Instant last = pair == null ? null : pair.lastFailedAt;
            Duration wait = remaining(seen, last, now, free, ACCOUNT_QUIET);
            if (!wait.isZero()) {
                throw tooMany(wait);
            }
            int next = counted(seen, last, now, ACCOUNT_QUIET) + 1;
            if (pair == null) {
                if (insert(user.id, address, at)) {
                    return new Claim(user.id, address, 0, null, at, null);
                }
            } else {
                long id = pair.id;
                int updated = QuarkusTransaction.requiringNew().call(() -> LoginFailure.update(
                        "failures = ?1, lastFailedAt = ?2 where id = ?3 and failures = ?4", next, at, id, seen));
                if (updated == 1) {
                    return new Claim(user.id, address, seen, last, at, null);
                }
            }
            // Another try of the pair was counted at the same moment: go on from what it left.
        }
        throw tooMany(FIRST_WAIT);
    }

    /**
     * Counts a try of an app code for the whole account, on top of its pair, or refuses it while
     * the account waits. A refused one is taken back from the pair, since nothing was looked at.
     */
    public Claim claimCode(Claim pair, Instant now) {
        for (int attempt = 1; attempt <= CLAIM_ATTEMPTS; attempt++) {
            User user = QuarkusTransaction.requiringNew().call(() -> User.findById(pair.userId()));
            int seen = user == null ? 0 : user.failedCodes;
            Instant last = user == null ? null : user.lastFailedCodeAt;
            Duration wait = remaining(seen, last, now, CODES_FREE, ACCOUNT_QUIET);
            if (!wait.isZero()) {
                release(pair);
                throw tooManyCodes(wait);
            }
            int next = counted(seen, last, now, ACCOUNT_QUIET) + 1;
            int updated = QuarkusTransaction.requiringNew().call(() -> User.update(
                    "failedCodes = ?1, lastFailedCodeAt = ?2 where id = ?3 and failedCodes = ?4", next, pair.at(), pair.userId(), seen));
            if (updated == 1) {
                return new Claim(pair.userId(), pair.address(), pair.failures(), pair.last(), pair.at(), new CodeCount(seen, last));
            }
        }
        release(pair);
        throw tooManyCodes(FIRST_WAIT);
    }

    /**
     * Takes back a try that turned out to be no failure and that says nothing about the rest: a
     * right password that a code still has to follow. The count goes back to where it was, the
     * failures before it stay. When others were counted since, only this one is taken off.
     */
    public void release(Claim claim) {
        QuarkusTransaction.requiringNew().run(() -> {
            int restored = LoginFailure.update(
                    "failures = ?1, lastFailedAt = ?2 where userId = ?3 and address = ?4 and lastFailedAt = ?5 and failures = ?6",
                    claim.failures(), claim.last() == null ? claim.at() : claim.last(), claim.userId(), claim.address(), claim.at(),
                    counted(claim.failures(), claim.last(), claim.at(), ACCOUNT_QUIET) + 1);
            if (restored == 0) {
                LoginFailure.update("failures = failures - 1 where userId = ?1 and address = ?2 and failures > 0",
                        claim.userId(), claim.address());
            }
            LoginFailure.delete("userId = ?1 and address = ?2 and failures = 0", claim.userId(), claim.address());
            if (claim.codes() != null) {
                CodeCount codes = claim.codes();
                int back = User.update("failedCodes = ?1, lastFailedCodeAt = ?2 where id = ?3 and lastFailedCodeAt = ?4 and failedCodes = ?5",
                        codes.failures(), codes.last(), claim.userId(), claim.at(),
                        counted(codes.failures(), codes.last(), claim.at(), ACCOUNT_QUIET) + 1);
                if (back == 0) {
                    User.update("failedCodes = failedCodes - 1 where id = ?1 and failedCodes > 0", claim.userId());
                }
            }
        });
    }

    /**
     * The first failure of a pair. False when another try made the row at the same moment.
     * An account keeps at most {@link #MAX_PAIRS} of them: past that the pairs that failed
     * least recently go, so that trying from ever more addresses cannot grow the table
     * without end. Such an address starts again with a fresh count, but by then the account
     * has long passed {@link #ACCOUNT_FREE} and a new pair has one free try.
     */
    private static boolean insert(long userId, String address, Instant at) {
        try {
            QuarkusTransaction.requiringNew().run(() -> {
                LoginFailure row = new LoginFailure();
                row.userId = userId;
                row.address = address;
                row.failures = 1;
                row.lastFailedAt = at;
                row.persist();
                trim(userId);
            });
            return true;
        } catch (PersistenceException e) {
            return false;
        } catch (RuntimeException e) {
            if (e.getCause() instanceof PersistenceException) {
                return false;
            }
            throw e;
        }
    }

    /** Deletes the pairs of the account beyond the newest {@link #MAX_PAIRS}. */
    static void trim(long userId) {
        if (LoginFailure.count("userId", userId) <= MAX_PAIRS) {
            return;
        }
        Object[] oldestKept = LoginFailure.getEntityManager().createQuery(
                        "select f.lastFailedAt, f.id from LoginFailure f where f.userId = ?1 order by f.lastFailedAt desc, f.id desc",
                        Object[].class)
                .setParameter(1, userId).setFirstResult(MAX_PAIRS - 1).setMaxResults(1).getSingleResult();
        LoginFailure.delete("userId = ?1 and (lastFailedAt < ?2 or (lastFailedAt = ?2 and id < ?3))",
                userId, oldestKept[0], oldestKept[1]);
    }

    /** Deletes the pairs that have been quiet long enough to be forgotten anyway, every hour. */
    @Scheduled(every = "1h", delayed = "5m", identity = "login-failure-sweep")
    void scheduledSweep() {
        sweep();
    }

    /** Deletes the pairs quiet for {@link #ACCOUNT_QUIET} and says how many. */
    @Transactional
    public long sweep() {
        return LoginFailure.delete("lastFailedAt < ?1", clock.instant().minus(ACCOUNT_QUIET));
    }

    /** The password or the code was wrong: it counts for the account and for the address too. */
    public void failed(User user, String address, Instant now) {
        Instant at = now.truncatedTo(ChronoUnit.MILLIS);
        boolean fresh = counted(user.failedLogins, user.lastFailedLoginAt, now, ACCOUNT_QUIET) == 0;
        QuarkusTransaction.requiringNew().run(() -> User.update(
                "failedLogins = " + (fresh ? "1" : "failedLogins + 1") + ", lastFailedLoginAt = ?1 where id = ?2", at, user.id));
        addressFailed(address, now);
    }

    /**
     * The person is who they say, with a code if the account asks for one: the pair is
     * forgotten, along with pairs of the account that have been quiet long enough, and the
     * account starts again from zero.
     */
    public void succeeded(User user, String address, Instant now) {
        QuarkusTransaction.requiringNew().run(() -> {
            LoginFailure.delete("userId = ?1 and (address = ?2 or lastFailedAt < ?3)", user.id, address, now.minus(ACCOUNT_QUIET));
            User.update("failedLogins = 0, lastFailedLoginAt = null, failedCodes = 0, lastFailedCodeAt = null where id = ?1", user.id);
        });
    }

    /** Forgets every address. For tests. */
    public synchronized void clear() {
        addresses.clear();
    }

    /** How many addresses are remembered. For tests. */
    synchronized int size() {
        return addresses.size();
    }

    static ApiException tooMany(Duration wait) {
        return new ApiException(429, "too_many_attempts",
                "Too many wrong passwords. Try again in " + describe(wait) + ".").retryAfter(wait);
    }

    private static ApiException tooManyCodes(Duration wait) {
        return new ApiException(429, "too_many_attempts",
                "Too many wrong codes. Try again in " + describe(wait) + ", or use a recovery code.").retryAfter(wait);
    }

    /** "1 second", "40 seconds", "3 minutes": rounded up, the way Retry-After is. */
    static String describe(Duration wait) {
        long seconds = Math.max((wait.toMillis() + 999) / 1000, 1);
        if (seconds < 60) {
            return seconds == 1 ? "1 second" : seconds + " seconds";
        }
        long minutes = (seconds + 59) / 60;
        return minutes == 1 ? "1 minute" : minutes + " minutes";
    }
}
