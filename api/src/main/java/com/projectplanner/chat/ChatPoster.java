package com.projectplanner.chat;

import com.projectplanner.auth.User;
import com.projectplanner.notification.NotificationMailer;
import com.projectplanner.project.Project;
import com.projectplanner.task.Task;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Tells the chat channels of an organisation what happened. A channel is not a person: it
 * gets one line however many people are notified of the same thing, and gets it when nobody
 * is. Call it inside the transaction that made the change. It only writes the line down, so
 * a rollback takes it back and a slow chat holds up nobody; {@link ChatDispatcher} sends it.
 */
@ApplicationScoped
public class ChatPoster {

    private static final int MAX_BODY = 500;
    /** How many tasks a line about several of them names. */
    private static final int NAMED = 5;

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

    /**
     * Somebody marked several tasks done in one go: one line for the tasks and one for the
     * milestones, however many they are. The first few are named.
     */
    public void tasksDone(Project project, List<Task> done, long actorId) {
        if (done.isEmpty()) {
            return;
        }
        if (done.size() == 1) {
            taskDone(project, done.getFirst(), actorId);
            return;
        }
        String page = "/projects/" + project.id + "/list";
        List<String> milestones = done.stream().filter(t -> t.milestone).map(t -> t.title).toList();
        List<String> tasks = done.stream().filter(t -> !t.milestone).map(t -> t.title).toList();
        List<Line> lines = new ArrayList<>();
        if (!milestones.isEmpty()) {
            lines.add(new Line(ChatEvent.MILESTONE_REACHED, (milestones.size() == 1 ? "Milestone" : milestones.size() + " milestones")
                    + " reached in " + project.name + ": " + named(milestones), page));
        }
        if (!tasks.isEmpty()) {
            User actor = User.findById(actorId);
            lines.add(new Line(ChatEvent.TASK_DONE, actor.name + " finished " + (tasks.size() == 1 ? named(tasks) + " in " + project.name
                    : tasks.size() + " tasks in " + project.name + ": " + named(tasks)), page));
        }
        post(project.organisationId, project.id, lines);
    }

    /** "A, B, C, D, E and 12 more", each cut short enough for all of them to fit into a message. */
    private static String named(List<String> titles) {
        String first = titles.stream().limit(NAMED).map(t -> ChatText.shorten(t, 60)).collect(Collectors.joining(", "));
        return titles.size() > NAMED ? first + " and " + (titles.size() - NAMED) + " more" : first;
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
