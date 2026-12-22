package com.projectplanner.task;

import com.projectplanner.calendar.OrgCalendars;
import com.projectplanner.activity.ActivityLog;
import com.projectplanner.attachment.Attachment;
import com.projectplanner.attachment.AttachmentFiles;
import com.projectplanner.auth.User;
import com.projectplanner.chat.ChatPoster;
import com.projectplanner.common.ApiException;
import com.projectplanner.label.TaskLabels;
import com.projectplanner.notification.NotificationType;
import com.projectplanner.notification.Notifier;
import com.projectplanner.notification.Notifier.TaskNotice;
import com.projectplanner.org.Membership;
import com.projectplanner.project.Phase;
import com.projectplanner.project.PlanChanged;
import com.projectplanner.project.Project;
import com.projectplanner.schedule.Rescheduler;
import com.projectplanner.schedule.ScheduledTask;
import com.projectplanner.task.TaskDtos.CreateTaskRequest;
import com.projectplanner.task.TaskDtos.TaskChange;
import com.projectplanner.task.TaskDtos.UpdateTaskRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static com.projectplanner.common.Text.blankToNull;

@ApplicationScoped
public class TaskService {

    private final ActivityLog activity;
    private final Notifier notifier;
    private final TaskMapper mapper;
    private final Clock clock;
    private final OrgCalendars calendars;

    private final AttachmentFiles attachmentFiles;
    private final Event<PlanChanged> planChanged;
    private final TaskLabels labels;
    private final ChatPoster chat;

    public TaskService(ActivityLog activity, Notifier notifier, TaskMapper mapper, Clock clock, OrgCalendars calendars,
                       AttachmentFiles attachmentFiles, Event<PlanChanged> planChanged, TaskLabels labels,
                       ChatPoster chat) {
        this.labels = labels;
        this.planChanged = planChanged;
        this.chat = chat;
        this.activity = activity;
        this.notifier = notifier;
        this.mapper = mapper;
        this.clock = clock;
        this.attachmentFiles = attachmentFiles;
        this.calendars = calendars;
    }

    /**
     * Takes the project's row before any task row is written. Rows are taken in one order
     * everywhere: the organisation's, then the project's, then its tasks'. A time write
     * locks the project and then reads the task, so a task write that took the task first
     * and the project last could wait on it the other way round. Taking it twice in one
     * transaction costs nothing more than a read.
     */
    void lockPlan(Project project) {
        Project.locked(project.id);
    }

    /** Moves and pushes in the working days of the project's organisation. */
    Rescheduler rescheduler(Project project) {
        return new Rescheduler(calendars.of(project.organisationId));
    }

    public Task create(Membership me, Project project, CreateTaskRequest request) {
        lockPlan(project);
        Instant now = Instant.now(clock);
        Task task = draft(project, request, now);
        task.phaseId = phaseIn(project, request.phaseId());
        if (request.parentId() != null) {
            Task parent = taskIn(project, request.parentId());
            if (parent.parentId != null) {
                throw ApiException.badRequest("nested_subtask", "Subtasks can't have subtasks of their own");
            }
            task.parentId = parent.id;
            if (task.phaseId == null) {
                task.phaseId = parent.phaseId;
            }
        }
        setDates(task, request.startDate(), request.dueDate());
        task.assigneeId = assigneeIn(project, request.assigneeId());
        task.position = nextPositions(project.id).getOrDefault(task.status, 0);
        task.persist();
        if (request.labelIds() != null) {
            labels.set(project, task.id, request.labelIds());
        }

        activity.record(project.organisationId, project.id, task.id, me.userId, "task.created",
                "Created " + (task.milestone ? "milestone " : "task ") + task.title);
        if (task.assigneeId != null) {
            notifyAssigned(me, project, task);
        }
        planChanged.fire(new PlanChanged(project.id));
        return task;
    }

    /**
     * A new task with what the request says about it alone, not saved yet. The phase, the parent,
     * the assignee, the dates and the position are still to be set. {@link TaskImporter} makes
     * its tasks with this too, so that a row of a file becomes what the same request would.
     */
    static Task draft(Project project, CreateTaskRequest request, Instant now) {
        Task task = new Task();
        task.projectId = project.id;
        task.title = request.title().trim();
        task.description = blankToNull(request.description());
        task.priority = request.priority() != null ? request.priority() : Priority.MEDIUM;
        task.estimateHours = request.estimateHours();
        task.milestone = request.milestone();
        setStatus(task, request.status() != null ? request.status() : TaskStatus.TODO, now);
        task.createdAt = now;
        task.updatedAt = now;
        return task;
    }

    public TaskChange update(Membership me, Project project, Task task, UpdateTaskRequest request) {
        lockPlan(project);
        Instant now = Instant.now(clock);
        LocalDate oldStart = task.startDate;
        LocalDate oldDue = task.dueDate;
        TaskStatus oldStatus = task.status;
        Long oldAssignee = task.assigneeId;

        if (request.title() != null) {
            task.title = request.title().trim();
        }
        if (request.description() != null) {
            task.description = blankToNull(request.description());
        }
        if (request.clearPhase()) {
            task.phaseId = null;
        } else if (request.phaseId() != null) {
            task.phaseId = phaseIn(project, request.phaseId());
        }
        if (request.priority() != null) {
            task.priority = request.priority();
        }
        if (request.estimateHours() != null) {
            task.estimateHours = request.estimateHours();
        }
        if (request.milestone() != null) {
            task.milestone = request.milestone();
        }
        if (request.clearDates()) {
            task.startDate = null;
            task.dueDate = null;
        } else if (request.startDate() != null || request.dueDate() != null || request.milestone() != null) {
            setDates(task,
                    request.startDate() != null ? request.startDate() : task.startDate,
                    request.dueDate() != null ? request.dueDate() : task.dueDate);
        }
        if (request.clearAssignee()) {
            task.assigneeId = null;
        } else if (request.assigneeId() != null) {
            task.assigneeId = assigneeIn(project, request.assigneeId());
        }
        if (request.labelIds() != null) {
            labels.set(project, task.id, request.labelIds());
        }
        if (request.status() != null) {
            setStatus(task, request.status(), now);
        }
        if (request.position() != null || task.status != oldStatus) {
            reorder(task, request.position());
        }
        task.updatedAt = now;

        if (oldStatus != task.status) {
            activity.record(project.organisationId, project.id, task.id, me.userId, "task.status",
                    "Moved " + task.title + " to " + label(task.status));
            if (task.status == TaskStatus.DONE) {
                chat.taskDone(project, task, me.userId);
            }
        }
        if (!Objects.equals(oldAssignee, task.assigneeId) && task.assigneeId != null) {
            notifyAssigned(me, project, task);
        }
        boolean datesChanged = !Objects.equals(oldStart, task.startDate) || !Objects.equals(oldDue, task.dueDate);
        List<Task> moved = List.of();
        if (datesChanged) {
            activity.record(project.organisationId, project.id, task.id, me.userId, "task.rescheduled",
                    "Rescheduled " + task.title + " to " + describeDates(task));
            moved = reschedule(me, project, Set.of(task.id));
        }
        planChanged.fire(new PlanChanged(project.id));
        return new TaskChange(mapper.toResponse(task), mapper.toResponses(moved));
    }

    /**
     * Moves a task by {@code days} working days, later or earlier, keeping its length
     * in working days, and pushes its dependants.
     */
    public TaskChange shift(Membership me, Project project, Task task, int days) {
        if (task.startDate == null && task.dueDate == null) {
            throw ApiException.badRequest("unscheduled", "Give the task dates before moving it on the timeline");
        }
        ScheduledTask moved = rescheduler(project).shift(task.toScheduled(), days);
        UpdateTaskRequest request = new UpdateTaskRequest(null, null, null, false, null, null, null,
                moved.start(), moved.due(), false, null, false, null, null, null);
        return update(me, project, task, request);
    }

    public void delete(Membership me, Project project, Task task) {
        lockPlan(project);
        activity.record(project.organisationId, project.id, null, me.userId, "task.deleted", "Deleted " + task.title);
        deleteWithSubtasks(List.of(task));
        planChanged.fire(new PlanChanged(project.id));
    }

    /**
     * Deletes these tasks and all of their subtasks, with their links and files, in as many
     * statements for many tasks as for one. A subtask may be among them next to its parent.
     * Returns the ids of everything that went.
     */
    List<Long> deleteWithSubtasks(List<Task> tasks) {
        Set<Long> all = new TreeSet<>(tasks.stream().map(t -> t.id).toList());
        Task.<Task>list("parentId in ?1", List.copyOf(all)).forEach(t -> all.add(t.id));
        // The rows of the attachments go with the tasks by the foreign key, the files once that is committed.
        attachmentFiles.deleteAfterCommit(Attachment.keysOfTasks(all));
        TaskDependency.delete("predecessorId in ?1 or successorId in ?1", all);
        // The subtasks first: deleting a parent takes them along by the foreign key.
        Task.delete("id in ?1 and parentId is not null", all);
        Task.delete("id in ?1", all);
        return List.copyOf(all);
    }

    /**
     * Applies the rescheduler to the project after {@code changed} moved and saves
     * the new dates. Returns the tasks that moved.
     */
    public List<Task> reschedule(Membership me, Project project, Set<Long> changed) {
        return reschedule(me, project, changed, false);
    }

    /**
     * After a link into {@code successor} was added or changed: the successor itself and
     * what is downstream of it, and nothing else. Other tasks that wait for the same
     * predecessor were not touched by the change, and stay where they are.
     */
    public List<Task> rescheduleFrom(Membership me, Project project, long successor) {
        lockPlan(project);
        List<Task> moved = reschedule(me, project, Set.of(successor), true);
        if (!moved.isEmpty()) {
            planChanged.fire(new PlanChanged(project.id));
        }
        return moved;
    }

    private List<Task> reschedule(Membership me, Project project, Set<Long> changed, boolean includeChanged) {
        List<Task> tasks = Task.forProject(project.id);
        List<ScheduledTask> scheduled = tasks.stream().map(Task::toScheduled).toList();
        var links = TaskDependency.forProject(project.id).stream().map(TaskDependency::toLink).toList();
        Rescheduler rescheduler = rescheduler(project);
        Map<Long, ScheduledTask> shifted = includeChanged
                ? rescheduler.propagateFrom(scheduled, links, changed)
                : rescheduler.propagate(scheduled, links, changed);
        if (shifted.isEmpty()) {
            return List.of();
        }
        Instant now = Instant.now(clock);
        List<Task> moved = new ArrayList<>();
        for (Task task : tasks) {
            ScheduledTask update = shifted.get(task.id);
            if (update != null) {
                task.startDate = update.start();
                task.dueDate = update.due();
                task.updatedAt = now;
                moved.add(task);
            }
        }
        moved.sort(Comparator.comparing((Task t) -> t.startDate).thenComparing(t -> t.id));
        activity.record(project.organisationId, project.id, null, me.userId, "task.cascade",
                moved.size() == 1 ? "Pushed back " + moved.getFirst().title + " to keep dependencies in order"
                        : "Pushed back " + moved.size() + " dependent tasks to keep dependencies in order");
        return moved;
    }

    static void setDates(Task task, LocalDate start, LocalDate due) {
        if (task.milestone) {
            LocalDate day = due != null ? due : start;
            task.startDate = day;
            task.dueDate = day;
            return;
        }
        if (start != null && due != null && due.isBefore(start)) {
            throw ApiException.badRequest("invalid_dates", "The due date can't be before the start date");
        }
        task.startDate = start;
        task.dueDate = due;
    }

    static void setStatus(Task task, TaskStatus status, Instant now) {
        if (status == TaskStatus.DONE && task.completedAt == null) {
            task.completedAt = now;
        } else if (status != TaskStatus.DONE) {
            task.completedAt = null;
        }
        task.status = status;
    }

    /** Puts the task at {@code position} in its board column and renumbers the others. */
    private static void reorder(Task task, Integer position) {
        List<Task> column = new ArrayList<>(Task.<Task>list(
                "projectId = ?1 and status = ?2 and parentId is null and id <> ?3 order by position, id",
                task.projectId, task.status, task.id));
        int index = position == null ? column.size() : Math.min(position, column.size());
        column.add(index, task);
        for (int i = 0; i < column.size(); i++) {
            column.get(i).position = i;
        }
    }

    /**
     * The place behind the last task of each board column. A column without tasks is not in it.
     * It is not the number of tasks: a column that lost a task from its middle has a gap, and
     * counting would put a new task in front of the last ones.
     */
    static Map<TaskStatus, Integer> nextPositions(long projectId) {
        Map<TaskStatus, Integer> next = new EnumMap<>(TaskStatus.class);
        Task.getEntityManager()
                .createQuery("select t.status, max(t.position) from Task t where t.projectId = ?1 and t.parentId is null group by t.status", Object[].class)
                .setParameter(1, projectId)
                .getResultList()
                .forEach(row -> next.put((TaskStatus) row[0], ((Number) row[1]).intValue() + 1));
        return next;
    }

    /**
     * Tells people about the tasks that one action gave them: one notification each, however
     * many tasks they are. It names the task when there is only one, and says how many otherwise.
     */
    void notifyAssigned(Membership me, Project project, Map<Long, List<Task>> given) {
        if (given.isEmpty()) {
            return;
        }
        User actor = User.findById(me.userId);
        List<TaskNotice> notices = given.entrySet().stream().map(entry -> {
            List<Task> theirs = entry.getValue();
            return theirs.size() == 1
                    ? new TaskNotice(entry.getKey(), theirs.getFirst().id, assigned(actor, theirs.getFirst().title, project))
                    : new TaskNotice(entry.getKey(), null, assigned(actor, theirs.size() + " tasks", project));
        }).toList();
        notifier.notifyEachAboutTasks(notices, project.organisationId, me.userId, NotificationType.ASSIGNED, project.id);
    }

    private static String assigned(User actor, String what, Project project) {
        return actor.name + " assigned you " + what + " in " + project.name;
    }

    void notifyAssigned(Membership me, Project project, Task task) {
        User actor = User.findById(me.userId);
        notifier.notify(task.assigneeId, project.organisationId, me.userId, NotificationType.ASSIGNED,
                assigned(actor, task.title, project), project.id, task.id);
        User assignee = User.findById(task.assigneeId);
        activity.record(project.organisationId, project.id, task.id, me.userId, "task.assigned",
                "Assigned " + task.title + " to " + assignee.name);
    }

    static Long phaseIn(Project project, Long phaseId) {
        if (phaseId == null) {
            return null;
        }
        Phase phase = Phase.findById(phaseId);
        if (phase == null || !Objects.equals(phase.projectId, project.id)) {
            throw ApiException.badRequest("unknown_phase", "Phase not found in this project");
        }
        return phase.id;
    }

    static Task taskIn(Project project, long taskId) {
        Task task = Task.findById(taskId);
        if (task == null || !Objects.equals(task.projectId, project.id)) {
            throw ApiException.badRequest("unknown_task", "Task not found in this project");
        }
        return task;
    }

    static Long assigneeIn(Project project, Long userId) {
        if (userId == null) {
            return null;
        }
        Membership membership = Membership.find(project.organisationId, userId)
                .filter(m -> m.role.isTeam())
                .orElseThrow(() -> ApiException.badRequest("unknown_assignee", "Tasks can only be assigned to team members"));
        return membership.userId;
    }

    private static String describeDates(Task task) {
        if (task.startDate == null && task.dueDate == null) {
            return "no dates";
        }
        if (Objects.equals(task.startDate, task.dueDate) || task.startDate == null) {
            return String.valueOf(task.dueDate);
        }
        return task.startDate + " – " + (task.dueDate == null ? "?" : task.dueDate);
    }

    static String label(TaskStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
