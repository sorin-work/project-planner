package com.projectplanner.chat;

import com.projectplanner.chat.ChatSender.Result;
import com.projectplanner.common.ApiException;
import com.projectplanner.mail.MailSettings;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.panache.common.Parameters;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.hibernate.LockOptions;
import org.hibernate.jpa.AvailableHints;
import org.jboss.logging.Logger;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/**
 * Sends what {@link ChatPoster} wrote down, every ten seconds and after it was committed.
 * Channels are taken one at a time, the one that has waited longest first and each once a
 * round with a few of its lines, so that one that does not answer holds up nobody for long
 * and no chat gets more than it takes (Slack asks for one message a second, Discord for
 * thirty a minute). The lines of a channel go out in the order they were written.
 *
 * <p>Several instances of the API can run the job at once. A run claims its lines in a short
 * transaction with the channel's row locked, sends them with no transaction open, and stamps
 * each outcome in another one. A run that dies leaves its lines to be taken on again once
 * their claim has run out. A line that the chat took but whose answer was lost is sent again.
 *
 * <p>What does not arrive: a chat that asks for a pause gets it. One that has an error or is
 * not there is tried again after 1, 2, 4, 8 and 16 minutes, and then the lines that waited
 * all that time are given up. A line the chat refuses is dropped, since it would refuse it
 * again. An address that no longer works switches the channel off, and the Settings page
 * says so. Channel rows are locked before their lines, everywhere.
 */
@ApplicationScoped
public class ChatDispatcher {

    private static final Logger LOG = Logger.getLogger(ChatDispatcher.class);
    static final int PER_CHANNEL = 5;
    static final int MAX_ATTEMPTS = 6;
    static final Duration FIRST_RETRY = Duration.ofMinutes(1);
    /** Longer than {@link #PER_CHANNEL} lines can take, each up to its timeouts. */
    static final Duration CLAIM = Duration.ofMinutes(5);
    static final Duration ROUND_BUDGET = Duration.ofMinutes(4);
    /** A line about yesterday is not worth sending, however long the chat asked to wait. */
    static final Duration MAX_AGE = Duration.ofDays(1);
    private static final int TESTS_AT_ONCE = 4;
    private static final String TEST_LINE = "This is a test message from project-planner. The channel is connected.";

    private final ChatAddresses addresses;
    private final ChatSender sender;
    private final Clock clock;
    private final String appUrl;
    /** A test message is sent while somebody waits for it. A slow chat must not take every request thread that way. */
    private final Semaphore tests = new Semaphore(TESTS_AT_ONCE);

    public ChatDispatcher(ChatAddresses addresses, ChatSender sender, Clock clock,
                          @ConfigProperty(name = "planner.app-url") Optional<String> appUrl) {
        this.addresses = addresses;
        this.sender = sender;
        this.clock = clock;
        this.appUrl = appUrl.filter(url -> !url.isBlank()).map(ChatDispatcher::checked).orElse(null);
    }

    /** APP_URL is only required for mail, so a bad one leaves the links out here and does not stop the server. */
    private static String checked(String appUrl) {
        try {
            return MailSettings.checkedAppUrl(appUrl);
        } catch (IllegalStateException e) {
            LOG.warn("APP_URL is not the address of a web app, so chat messages have no links");
            return null;
        }
    }

    @Scheduled(identity = "chat-messages", every = "10s", delayed = "20s",
            concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void everyTenSeconds() {
        run();
    }

    /** The channel as it was when its lines were taken on. {@code sealed} tells later whether it still has the same address. */
    private record Target(long channelId, ChatKind kind, String sealed) {
    }

    private record Waiting(long id, String body, String page) {
    }

    private record Batch(Target target, String token, List<Waiting> messages) {
    }

    /** One round of the job. Answers how many messages arrived. */
    public int run() {
        Instant deadline = clock.instant().plus(ROUND_BUDGET);
        if (!QuarkusTransaction.requiringNew().call(() -> sweep(clock.instant()))) {
            return 0;
        }
        Set<Long> done = new HashSet<>();
        int sent = 0;
        while (clock.instant().isBefore(deadline)) {
            Optional<Batch> batch = QuarkusTransaction.requiringNew().call(() -> claimNext(clock.instant(), done));
            if (batch.isEmpty()) {
                break;
            }
            done.add(batch.get().target().channelId());
            sent += send(batch.get());
        }
        return sent;
    }

    /** Drops the lines nobody waits for: of channels that are gone or off, and old ones. Answers whether any are left. */
    private boolean sweep(Instant now) {
        if (ChatMessage.count() == 0) {
            return false;
        }
        ChatMessage.delete("createdAt < ?1 or channelId not in (select c.id from ChatChannel c where c.active = true)", now.minus(MAX_AGE));
        return true;
    }

    /**
     * Takes on the next channel, in one short transaction. Its row is locked with SKIP LOCKED,
     * so that two runs never read the lines of one channel at the same time, and a channel
     * that has lines under a claim is left alone, so that they stay in order. The batch has no
     * messages when there turned out to be nothing to do.
     */
    private Optional<Batch> claimNext(Instant now, Set<Long> done) {
        TypedQuery<Long> next = ChatMessage.getEntityManager().createQuery("""
                select m.channelId from ChatMessage m join ChatChannel c on c.id = m.channelId
                where (c.sendAfter is null or c.sendAfter <= :now) and (m.claimedUntil is null or m.claimedUntil <= :now)
                """ + (done.isEmpty() ? "" : " and c.id not in :done") + " group by m.channelId order by min(m.id)", Long.class)
                .setParameter("now", now).setMaxResults(1);
        if (!done.isEmpty()) {
            next.setParameter("done", done);
        }
        List<Long> found = next.getResultList();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        long channelId = found.getFirst();
        ChatChannel channel = ChatChannel.<ChatChannel>find("id", channelId)
                .withLock(LockModeType.PESSIMISTIC_WRITE)
                .withHint(AvailableHints.HINT_SPEC_LOCK_TIMEOUT, LockOptions.SKIP_LOCKED)
                .firstResult();
        if (channel == null || (channel.sendAfter != null && channel.sendAfter.isAfter(now))
                || ChatMessage.count("channelId = ?1 and claimedUntil > ?2", channelId, now) > 0) {
            return Optional.of(new Batch(new Target(channelId, null, null), null, List.of()));
        }
        List<Waiting> messages = new ArrayList<>();
        List<Long> unwanted = new ArrayList<>();
        // The channel may have been changed since the line was written: what it no longer wants is
        // not sent, above all an amount that somebody has just unticked.
        for (ChatMessage m : ChatMessage.<ChatMessage>find("channelId = ?1 order by id", channelId).page(0, PER_CHANNEL).list()) {
            if (channel.wants(m.event, m.projectId)) {
                messages.add(new Waiting(m.id, m.body, m.page));
            } else {
                unwanted.add(m.id);
            }
        }
        if (!unwanted.isEmpty()) {
            ChatMessage.delete("id in ?1", unwanted);
        }
        String token = UUID.randomUUID().toString();
        if (!messages.isEmpty()) {
            ChatMessage.update("claimedUntil = ?1, claimToken = ?2 where id in ?3", now.plus(CLAIM), token,
                    messages.stream().map(Waiting::id).toList());
        }
        return Optional.of(new Batch(new Target(channelId, channel.kind, channel.address), token, messages));
    }

    /** Sends the lines one after the other, and stops at the first that says the next would not arrive either. */
    private int send(Batch batch) {
        int sent = 0;
        for (Waiting message : batch.messages()) {
            Result result = call(batch.target(), message.body(), message.page());
            QuarkusTransaction.requiringNew().run(() -> settle(batch, message, result, clock.instant()));
            if (result.delivered()) {
                sent++;
            } else {
                LOG.warnf("A message to chat channel %d did not arrive: %s", batch.target().channelId(), result.failure());
                if (result.failure() != ChatFailure.REFUSED) {
                    break;
                }
            }
        }
        return sent;
    }

    /** The call itself. No transaction is open here. */
    private Result call(Target target, String line, String page) {
        String address;
        try {
            address = addresses.open(target.sealed());
        } catch (IllegalArgumentException e) {
            return Result.failed(ChatFailure.UNREADABLE);
        }
        // Checked again, not only when it was saved: CHAT_WEBHOOK_HOSTS may name fewer hosts by now.
        Optional<URI> uri = addresses.check(target.kind(), address);
        if (uri.isEmpty()) {
            return Result.failed(ChatFailure.NOT_ALLOWED);
        }
        return sender.send(uri.get(), ChatText.payload(target.kind(), line, appUrl == null ? null : appUrl + page));
    }

    private void settle(Batch batch, Waiting message, Result result, Instant now) {
        long channelId = batch.target().channelId();
        boolean sameAddress = record(batch.target(), result, now);
        if (result.delivered() || result.failure() == ChatFailure.REFUSED) {
            ChatMessage.delete("id = ?1 and claimToken = ?2", message.id(), batch.token());
            return;
        }
        ChatMessage.update("claimedUntil = null, claimToken = null where channelId = ?1 and claimToken = ?2", channelId, batch.token());
        // With another address since, the lines are tried there and this outcome says nothing about it.
        if (!sameAddress) {
            return;
        }
        if (result.failure().switchesOff()) {
            ChatMessage.delete("channelId", channelId);
        } else if (result.failure() != ChatFailure.RATE_LIMITED) {
            // Every line that waits has waited through this try, so all of them count it. Otherwise
            // a long outage would leave a queue that is tried line by line for days.
            ChatMessage.update("attempts = attempts + 1 where channelId = ?1", channelId);
            int attempts = ChatMessage.<ChatMessage>find("channelId = ?1 order by attempts desc", channelId).page(0, 1)
                    .firstResultOptional().map(m -> m.attempts).orElse(1);
            long givenUp = ChatMessage.delete("channelId = ?1 and attempts >= ?2", channelId, MAX_ATTEMPTS);
            if (givenUp > 0) {
                LOG.warnf("Gave up %d messages to chat channel %d after %d attempts", givenUp, channelId, MAX_ATTEMPTS);
            }
            Duration pause = FIRST_RETRY.multipliedBy(1L << (Math.min(attempts, MAX_ATTEMPTS - 1) - 1));
            ChatChannel.update("sendAfter = ?1 where id = ?2", now.plus(pause), channelId);
        }
    }

    /**
     * Writes the outcome on the channel: only the columns of the outcome, and only when it
     * still has the address that was called. Answers whether it does.
     */
    private boolean record(Target target, Result result, Instant now) {
        Parameters where = Parameters.with("now", now).and("id", target.channelId()).and("address", target.sealed());
        String same = " where id = :id and address = :address";
        if (result.delivered()) {
            return ChatChannel.update("lastSuccessAt = :now, lastFailure = null, sendAfter = null" + same, where) > 0;
        }
        where.and("failure", result.failure());
        String failed = "lastFailureAt = :now, lastFailure = :failure";
        if (result.failure().switchesOff()) {
            return ChatChannel.update(failed + ", active = false" + same, where) > 0;
        }
        if (result.failure() == ChatFailure.RATE_LIMITED) {
            return ChatChannel.update(failed + ", sendAfter = :after" + same, where.and("after", now.plus(result.pause()))) > 0;
        }
        return ChatChannel.update(failed + same, where) > 0;
    }

    /**
     * Sends a test message now, while somebody waits for it, and answers whether it arrived.
     * Call it with no transaction open. A channel that is off can be tested before it is
     * switched on again.
     */
    public boolean test(ChatChannel channel) {
        Duration wait = channel.sendAfter == null ? Duration.ZERO : Duration.between(clock.instant(), channel.sendAfter);
        if (channel.lastFailure == ChatFailure.RATE_LIMITED && wait.isPositive()) {
            throw new ApiException(429, "chat_busy", "The chat asked for a pause. Try again later.").retryAfter(wait);
        }
        if (!tests.tryAcquire()) {
            throw new ApiException(429, "chat_busy", "Other test messages are on their way. Try again in a moment.")
                    .retryAfter(Duration.ofSeconds(10));
        }
        try {
            Target target = new Target(channel.id, channel.kind, channel.address);
            Result result = call(target, TEST_LINE, "/settings?org=" + channel.organisationId);
            QuarkusTransaction.requiringNew().run(() -> record(target, result, clock.instant()));
            return result.delivered();
        } finally {
            tests.release();
        }
    }
}
