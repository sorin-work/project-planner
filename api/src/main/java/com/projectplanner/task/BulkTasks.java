package com.projectplanner.task;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.auth.User;
import com.projectplanner.chat.ChatPoster;
import com.projectplanner.common.ApiException;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.notification.Notifier;
import com.projectplanner.org.Membership;
import com.projectplanner.project.Phase;
import com.projectplanner.project.PlanChanged;
import com.projectplanner.project.Project;
import com.projectplanner.schedule.Rescheduler;
import com.projectplanner.schedule.ScheduledTask;
import com.projectplanner.task.TaskDtos.BulkTaskChange;
import com.projectplanner.task.TaskDtos.BulkTaskRequest;
import com.projectplanner.task.TaskDtos.TaskName;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One change to several tasks of a project, by the rules of {@link TaskService} for a single
 * one. What a single change does per task is done once here: the columns of the board are
 * renumbered, the plan is rescheduled, a person is notified, and the activity log gets one
 * line. The number of statements does not depend on how many tasks are changed.
 */
@ApplicationScoped
public class BulkTasks {

    private final TaskService tasks;
    private final TaskMapper mapper;
    private final ActivityLog activity;
    private final Notifier notifier;
    private final Clock clock;
    private final Event<PlanChanged> planChanged;
    private final ChatPoster chat;

    public BulkTasks(TaskService tasks, TaskMapper mapper, ActivityLog activity, Notifier notifier, Clock clock,
                     Event<PlanChanged> planChanged, ChatPoster chat) {
        this.chat = chat;
        this.tasks = tasks;
        this.mapper = mapper;
        this.activity = activity;
        this.notifier = notifier;
        this.clock = clock;
        this.planChanged = planChanged;
    }

    /** In the caller's transaction: whatever is refused here leaves every task as it was. */
    public BulkTaskChange change(Membership me, Project project, BulkTaskRequest request) {
        if (request.changes() != 1) {
            throw ApiException.badRequest("one_change", "Send exactly one change for the tasks");
        }
        // The tasks are read under the lock, so that they are as the change before this one left them.
        tasks.lockPlan(project);
        List<Task> chosen = chosen(project, request.taskIds());
        if (request.delete()) {
            return delete(me, project, chosen);
        }
        if (request.shiftDays() != null) {
            return shift(me, project, chosen, request.shiftDays());
        }
        List<Task> changed;
        if (request.status() != null) {
            changed = setStatus(me, project, chosen, request.status());
        } else if (request.priority() != null) {
            changed = differing(chosen, t -> t.priority != request.priority());
            changed.forEach(t -> t.priority = request.priority());
            record(me, project, changed, "task.priority", "Set the priority of ", " to " + request.priority().name().toLowerCase(Locale.ROOT));
        } else if (request.phaseId() != null || request.clearPhase()) {
            changed = setPhase(me, project, chosen, TaskService.phaseIn(project, request.phaseId()));
        } else {
            changed = assign(me, project, chosen, TaskService.assigneeIn(project, request.assigneeId()));
        }
        if (changed.isEmpty()) {
            return new BulkTaskChange(List.of(), List.of(), List.of(), List.of());
        }
        touch(changed);
        planChanged.fire(new PlanChanged(project.id));
        return new BulkTaskChange(mapper.toResponses(changed), List.of(), List.of(), List.of());
    }

    /** The tasks with these ids, each once, or a refusal when one of them is not in the project (any more). */
    private static List<Task> chosen(Project project, Collection<Long> taskIds) {
        Set<Long> ids = new LinkedHashSet<>(taskIds);
        List<Task> chosen = Task.list("projectId = ?1 and id in ?2 order by position, id", project.id, ids);
        if (chosen.size() != ids.size()) {
            throw ApiException.badRequest("unknown_task", ids.size() == 1 ? "Task not found in this project"
                    : "Some of these tasks are not in this project any more. Nothing was changed.");
        }
        return chosen;
    }

    /**
     * The cards go to the end of their new column, in the order they were in on the board, and
     * the columns they left close up. A subtask has no card, so its place stays as it is.
     */
    private List<Task> setStatus(Membership me, Project project, List<Task> chosen, TaskStatus status) {
        List<Task> changed = differing(chosen, t -> t.status != status);
        if (changed.isEmpty()) {
            return changed;
        }
        Set<TaskStatus> columns = EnumSet.of(status);
        changed.forEach(t -> columns.add(t.status));
        List<Task> cards = Task.list("projectId = ?1 and parentId is null and status in ?2 order by position, id", project.id, columns);
        Set<Task> moving = new HashSet<>(changed);
        for (TaskStatus column : columns) {
            List<Task> cardsAfter = new ArrayList<>(cards.stream().filter(t -> t.status == column && !moving.contains(t)).toList());
            if (column == status) {
                for (TaskStatus from : TaskStatus.values()) {
                    cards.stream().filter(t -> t.status == from && moving.contains(t)).forEach(cardsAfter::add);
                }
            }
            for (int i = 0; i < cardsAfter.size(); i++) {
                cardsAfter.get(i).position = i;
            }
        }
        Instant now = Instant.now(clock);
        changed.forEach(t -> TaskService.setStatus(t, status, now));
        record(me, project, changed, "task.status", "Moved ", " to " + TaskService.label(status));
        if (status == TaskStatus.DONE) {
            chat.tasksDone(project, changed, me.userId);
        }
        return changed;
    }

    private List<Task> setPhase(Membership me, Project project, List<Task> chosen, Long phaseId) {
        List<Task> changed = differing(chosen, t -> !Objects.equals(t.phaseId, phaseId));
        changed.forEach(t -> t.phaseId = phaseId);
        if (!changed.isEmpty()) {
            String where = phaseId == null ? " out of their phase" : " to the phase " + Phase.<Phase>findById(phaseId).name;
            record(me, project, changed, "task.phase", "Moved ", changed.size() == 1 && phaseId == null ? " out of its phase" : where);
        }
        return changed;
    }

    /** One notification for the person, however many tasks it is. Tasks they already have do not count. */
    private List<Task> assign(Membership me, Project project, List<Task> chosen, Long assigneeId) {
        List<Task> changed = differing(chosen, t -> !Objects.equals(t.assigneeId, assigneeId));
        changed.forEach(t -> t.assigneeId = assigneeId);
        if (changed.isEmpty()) {
            return changed;
        }
        if (assigneeId == null) {
            record(me, project, changed, "task.unassigned", "Left ", " with nobody assigned");
        } else if (changed.size() == 1) {
            tasks.notifyAssigned(me, project, changed.getFirst());
        } else {
            User actor = User.findById(me.userId);
            User assignee = User.findById(assigneeId);
            notifier.notify(assigneeId, project.organisationId, me.userId, NotificationType.ASSIGNED,
                    actor.name + " assigned you " + changed.size() + " tasks in " + project.name, project.id, null);
            record(me, project, changed, "task.assigned", "Assigned ", " to " + assignee.name);
        }
        return changed;
    }

    /**
     * Every chosen task moves by the same number of working days, a parent and its subtask
     * once each, and only then is the rest of the plan pushed, once. A chosen task is never
     * pushed on top of its move, so the chosen ones keep their places relative to each other.
     */
    private BulkTaskChange shift(Membership me, Project project, List<Task> chosen, int days) {
        List<TaskName> withoutDates = chosen.stream().filter(t -> t.startDate == null && t.dueDate == null)
                .map(t -> new TaskName(t.id, t.title)).toList();
        List<Task> changed = days == 0 ? List.of() : differing(chosen, t -> t.startDate != null || t.dueDate != null);
        if (changed.isEmpty()) {
            return new BulkTaskChange(List.of(), List.of(), List.of(), withoutDates);
        }
        Rescheduler rescheduler = tasks.rescheduler(project);
        for (Task task : changed) {
            ScheduledTask moved = rescheduler.shift(task.toScheduled(), days);
            task.startDate = moved.start();
            task.dueDate = moved.due();
        }
        touch(changed);
        int by = Math.abs(days);
        record(me, project, changed, "task.rescheduled", "Moved ",
                " " + by + (by == 1 ? " working day " : " working days ") + (days > 0 ? "later" : "earlier"));
        List<Task> pushed = tasks.reschedule(me, project, changed.stream().map(t -> t.id).collect(Collectors.toSet()));
        planChanged.fire(new PlanChanged(project.id));
        return new BulkTaskChange(mapper.toResponses(changed), mapper.toResponses(pushed), List.of(), withoutDates);
    }

    private BulkTaskChange delete(Membership me, Project project, List<Task> chosen) {
        List<Long> deleted = tasks.deleteWithSubtasks(chosen);
        activity.record(project.organisationId, project.id, null, me.userId, "task.deleted", deletedLine(chosen, deleted.size()));
        planChanged.fire(new PlanChanged(project.id));
        return new BulkTaskChange(List.of(), List.of(), deleted, List.of());
    }

    /** The names are in the line because they are nowhere else afterwards. The log cuts it at its length. */
    private static String deletedLine(List<Task> chosen, int deleted) {
        String names = chosen.stream().map(t -> t.title).collect(Collectors.joining(", "));
        if (chosen.size() == 1) {
            return "Deleted " + names;
        }
        int parents = (int) chosen.stream().filter(t -> t.parentId == null).count();
        int subtasks = deleted - parents;
        String counts = Stream.of(count(parents, "task"), count(subtasks, "subtask")).filter(c -> !c.isEmpty())
                .collect(Collectors.joining(" and "));
        return "Deleted " + counts + ": " + names;
    }

    private static String count(int n, String what) {
        return n == 0 ? "" : n + " " + what + (n == 1 ? "" : "s");
    }

    private static List<Task> differing(List<Task> chosen, Predicate<Task> differs) {
        return chosen.stream().filter(differs).toList();
    }

    private void touch(List<Task> changed) {
        Instant now = Instant.now(clock);
        changed.forEach(t -> t.updatedAt = now);
    }

    /** One line for all of them: with the title and a link when it is one task, with the count when it is more. */
    private void record(Membership me, Project project, List<Task> changed, String action, String before, String after) {
        if (changed.isEmpty()) {
            return;
        }
        Task only = changed.size() == 1 ? changed.getFirst() : null;
        activity.record(project.organisationId, project.id, only == null ? null : only.id, me.userId, action,
                before + (only == null ? changed.size() + " tasks" : only.title) + after);
    }
}
