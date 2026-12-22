package com.projectplanner.chat;

import com.projectplanner.auth.User;
import com.projectplanner.notification.NotificationMailer;
import com.projectplanner.project.Project;
import com.projectplanner.task.Task;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Tells the chat channels of an organisation what happened. A channel is not a person: it
 * gets one line however many people are notified of the same thing, and gets it when nobody
 * is. Call it inside the transaction that made the change. It only writes the line down, so
 * a rollback takes it back and a slow chat holds up nobody; {@link ChatDispatcher} sends it.
 */
@ApplicationScoped
public class ChatPoster {

    private static final int MAX_BODY = 500;

    private final Clock clock;

    public ChatPoster(Clock clock) {
        this.clock = clock;
    }

    /** One thing to say. {@code page} is the page of the web app it is about, without the organisation. */
    public record Line(ChatEvent event, String text, String page) {
    }

    /** Somebody marked a task done. A milestone is announced as reached instead, not as both. */
    public void taskDone(Project project, Task task, long actorId) {
        String page = "/projects/" + project.id + "/list?task=" + task.id;
        Line line;
        if (task.milestone) {
            line = new Line(ChatEvent.MILESTONE_REACHED, "Milestone reached in " + project.name + ": " + task.title, page);
        } else {
            User actor = User.findById(actorId);
            line = new Line(ChatEvent.TASK_DONE, actor.name + " finished " + task.title + " in " + project.name, page);
        }
        post(project.organisationId, project.id, List.of(line));
    }

    /** A line that opens the project's Overview. */
    public static Line aboutProject(Project project, ChatEvent event, String text) {
        return new Line(event, text, "/projects/" + project.id + "/overview");
    }

    public void timesheetSubmitted(long organisationId, String text) {
        post(organisationId, null, List.of(new Line(ChatEvent.TIMESHEET_SUBMITTED, text, "/approvals")));
    }

    /** Lines about one project, or about none, with one query for the channels however many lines there are. */
    public void post(long organisationId, Long projectId, List<Line> lines) {
        List<ChatChannel> channels = ChatChannel.list("organisationId = ?1 and active = true order by id", organisationId);
        Instant now = Instant.now(clock);
        for (Line line : lines) {
            for (ChatChannel channel : channels) {
                if (channel.wants(line.event(), projectId)) {
                    ChatMessage message = new ChatMessage();
                    message.channelId = channel.id;
                    message.event = line.event();
                    message.projectId = projectId;
                    message.body = ChatText.shorten(line.text(), MAX_BODY);
                    message.page = NotificationMailer.withOrganisation(line.page(), organisationId);
                    message.createdAt = now;
                    message.persist();
                }
            }
        }
    }
}
