package com.projectplanner.notification;

import com.projectplanner.mail.MailSettings;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Creates notifications. People are never notified about their own actions, nor about a
 * type they switched off. No mail is sent from here: this runs inside the transaction of
 * the request, so a slow mail server would hold the request up and a rollback would come
 * too late to take the mail back. A notification that is to be mailed is left with no
 * {@code emailedAt}, and {@link NotificationMailer} sends it once it is committed.
 */
@ApplicationScoped
public class Notifier {

    private final Clock clock;
    private final NotificationPreferences preferences;
    private final MailSettings mail;

    public Notifier(Clock clock, NotificationPreferences preferences, MailSettings mail) {
        this.clock = clock;
        this.preferences = preferences;
        this.mail = mail;
    }

    public void notify(long userId, long organisationId, Long actorId, NotificationType type, String message,
                       Long projectId, Long taskId) {
        create(userId, organisationId, actorId, type, message, projectId, taskId, null, preferences.of(userId, type));
    }

    /**
     * Several people about one thing, each with a type of their own, in the order given. Their
     * choices are read in one query, so that a comment that mentions ten people does not ask
     * ten times.
     */
    public void notifyEach(Map<Long, NotificationType> recipients, long organisationId, Long actorId,
                           Function<NotificationType, String> message, Long projectId, Long taskId) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(recipients.keySet());
        recipients.forEach((userId, type) -> create(userId, organisationId, actorId, type, message.apply(type),
                projectId, taskId, null, choices.get(userId).get(type)));
    }

    /** Several people, one type, one thing: their choices are read in one query. */
    public void notifyAll(Collection<Long> userIds, long organisationId, Long actorId, NotificationType type, String message,
                          Long projectId, Long taskId) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(userIds);
        userIds.forEach(userId -> create(userId, organisationId, actorId, type, message, projectId, taskId, null,
                choices.get(userId).get(type)));
    }

    /**
     * Several people, one type, each with a message and perhaps a task of their own, in the order
     * given. For one action that touches many tasks: a person is told once and not once per task.
     */
    public void notifyEachAboutTasks(Collection<TaskNotice> notices, long organisationId, Long actorId, NotificationType type,
                                     Long projectId) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(notices.stream().map(TaskNotice::userId).distinct().toList());
        notices.forEach(n -> create(n.userId(), organisationId, actorId, type, n.message(), projectId, n.taskId(), null,
                choices.get(n.userId()).get(type)));
    }

    /** One person's notification about tasks of a project. {@code taskId} is null when it is about several. */
    public record TaskNotice(long userId, Long taskId, String message) {
    }

    /** {@link #notifyAboutWeek} for several people, with one query for their choices. */
    public void notifyAllAboutWeek(Collection<Long> userIds, long organisationId, Long actorId, NotificationType type,
                                   String message, LocalDate weekStart) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(userIds);
        userIds.forEach(userId -> create(userId, organisationId, actorId, type, message, null, null, weekStart,
                choices.get(userId).get(type)));
    }

    /**
     * Several weeks, each to its own person with a message of its own, in the order given. Their
     * choices are read in one query, so that approving a dozen weeks does not ask a dozen times.
     */
    public void notifyEachAboutWeek(Collection<WeekNotice> notices, long organisationId, Long actorId, NotificationType type) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(notices.stream().map(WeekNotice::userId).distinct().toList());
        notices.forEach(n -> create(n.userId(), organisationId, actorId, type, n.message(), null, null, n.weekStart(),
                choices.get(n.userId()).get(type)));
    }

    /** One person's notification about one of their weeks. */
    public record WeekNotice(long userId, LocalDate weekStart, String message) {
    }

    /** A timesheet notification: it has no project or task, but says which week it is about. */
    public void notifyAboutWeek(long userId, long organisationId, Long actorId, NotificationType type, String message,
                                LocalDate weekStart) {
        create(userId, organisationId, actorId, type, message, null, null, weekStart, preferences.of(userId, type));
    }

    /** Several people about one invoice, with nobody as the sender, and one query for their choices. */
    public void notifyAllAboutInvoice(Collection<Long> userIds, long organisationId, NotificationType type, String message,
                                      long invoiceId) {
        Map<Long, Map<NotificationType, Delivery>> choices = preferences.of(userIds);
        userIds.forEach(userId -> create(userId, organisationId, null, type, message, null, null, null, invoiceId,
                choices.get(userId).get(type)));
    }

    private void create(long userId, long organisationId, Long actorId, NotificationType type, String message,
                        Long projectId, Long taskId, LocalDate weekStart, Delivery delivery) {
        create(userId, organisationId, actorId, type, message, projectId, taskId, weekStart, null, delivery);
    }

    private void create(long userId, long organisationId, Long actorId, NotificationType type, String message,
                        Long projectId, Long taskId, LocalDate weekStart, Long invoiceId, Delivery delivery) {
        if (Objects.equals(userId, actorId) || delivery == Delivery.OFF) {
            return;
        }
        Notification notification = new Notification();
        notification.userId = userId;
        notification.organisationId = organisationId;
        notification.actorId = actorId;
        notification.type = type;
        notification.message = message.length() > 500 ? message.substring(0, 499) + "…" : message;
        notification.projectId = projectId;
        notification.taskId = taskId;
        notification.weekStart = weekStart;
        notification.invoiceId = invoiceId;
        notification.createdAt = Instant.now(clock);
        // Nothing to send: in the app only, or no mail on this server. Turning mail on
        // later does not send what came before.
        if (delivery != Delivery.EMAIL || !mail.enabled()) {
            notification.emailedAt = notification.createdAt;
        }
        notification.persist();
    }
}
