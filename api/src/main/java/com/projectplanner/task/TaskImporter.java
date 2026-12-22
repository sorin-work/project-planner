package com.projectplanner.task;

import com.projectplanner.activity.ActivityLog;
import com.projectplanner.common.ApiException;
import com.projectplanner.org.Membership;
import com.projectplanner.org.Role;
import com.projectplanner.project.PlanChanged;
import com.projectplanner.project.Project;
import com.projectplanner.task.ImportPlan.Existing;
import com.projectplanner.task.ImportPlan.Person;
import com.projectplanner.task.ImportPlan.PhaseFacts;
import com.projectplanner.task.ImportPlan.PhasePlan;
import com.projectplanner.task.ImportPlan.Row;
import com.projectplanner.task.ImportPlan.TaskFacts;
import com.projectplanner.task.TaskImportDtos.ImportRequest;
import com.projectplanner.task.TaskImportDtos.ImportResponse;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.persistence.EntityManager;
import jakarta.validation.Validator;
import org.hibernate.Session;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Makes many tasks from the rows of a file, all of them or none. {@link ImportPlan} says what
 * the rows become. This reads what it needs for that and writes the result.
 *
 * <p>A thousand rows cost as many reads as ten. The tasks and phases are not saved one entity
 * at a time, since a table with identity keys gets a statement for each, but in batches
 * on the session's own connection, in the caller's transaction.
 */
@ApplicationScoped
public class TaskImporter {

    /** Rows that go to the database in one batch. */
    private static final int BATCH = 250;

    /**
     * The most tasks a project can have after an import. Every view of a project loads all of
     * them, and a file that is imported ten times by mistake should not make a project that no
     * longer opens. Not final, so that a test can lower it.
     */
    static int maxProjectTasks = 10_000;

    private final TaskService tasks;
    private final ActivityLog activity;
    private final Event<PlanChanged> planChanged;
    private final EntityManager em;
    private final Validator validator;
    private final Clock clock;

    public TaskImporter(TaskService tasks, ActivityLog activity, Event<PlanChanged> planChanged, EntityManager em, Validator validator,
                        Clock clock) {
        this.tasks = tasks;
        this.activity = activity;
        this.planChanged = planChanged;
        this.em = em;
        this.validator = validator;
        this.clock = clock;
    }

    public ImportResponse run(Membership me, Project project, ImportRequest request) {
        if (!request.dryRun()) {
            // Before anything is read: the parents and the places in the columns have to hold until the end.
            tasks.lockPlan(project);
        }
        Existing existing = existing(project);
        if (existing.tasks().size() + request.rows().size() > maxProjectTasks) {
            throw ApiException.conflict("too_many_tasks", "A project can have up to " + maxProjectTasks + " tasks after an import, and this one has "
                    + existing.tasks().size() + " already");
        }
        ImportPlan plan = new ImportPlan(project, request, existing, me.role.canManage(), validator, Instant.now(clock));
        boolean write = !request.dryRun() && !plan.hasMistakes();
        if (write) {
            write(me, project, plan);
        }
        return new ImportResponse(write, plan.answer(), plan.newPhases().stream().map(phase -> phase.name).toList());
    }

    private Existing existing(Project project) {
        List<PhaseFacts> phases = em.createQuery("select p.id, p.name from Phase p where p.projectId = ?1 order by p.position, p.id", Object[].class)
                .setParameter(1, project.id).getResultList().stream()
                .map(r -> new PhaseFacts((Long) r[0], (String) r[1])).toList();
        List<TaskFacts> all = em.createQuery("select t.id, t.title, t.parentId, t.phaseId from Task t where t.projectId = ?1 order by t.id", Object[].class)
                .setParameter(1, project.id).getResultList().stream()
                .map(r -> new TaskFacts((Long) r[0], (String) r[1], (Long) r[2], (Long) r[3])).toList();
        List<Person> team = em.createQuery("""
                        select u.id, u.name, u.email from User u, Membership m
                        where m.userId = u.id and m.organisationId = ?1 and m.role in ?2 order by u.id
                        """, Object[].class)
                .setParameter(1, project.organisationId)
                .setParameter(2, Arrays.stream(Role.values()).filter(Role::isTeam).toList())
                .getResultList().stream()
                .map(r -> new Person((Long) r[0], (String) r[1], (String) r[2])).toList();
        return new Existing(phases, all, team);
    }

    private void write(Membership me, Project project, ImportPlan plan) {
        insertPhases(project, plan.newPhases());
        for (Row row : plan.rows()) {
            row.task.phaseId = row.phase == null ? null : row.phase.id;
        }

        List<Task> parents = plan.rows().stream().filter(row -> !row.isSubtask()).map(row -> row.task).toList();
        Map<TaskStatus, Integer> next = TaskService.nextPositions(project.id);
        for (Task task : parents) {
            task.position = next.getOrDefault(task.status, 0);
            next.put(task.status, task.position + 1);
        }
        insertTasks(parents);

        // Subtasks are not on the board. They all get the last place a subtask has, and the order they are
        // made in decides among them: behind the ones that are there, and as in the file.
        List<Row> subtasks = plan.rows().stream().filter(Row::isSubtask).toList();
        if (!subtasks.isEmpty()) {
            int last = em.createQuery("select coalesce(max(t.position), 0) from Task t where t.projectId = ?1 and t.parentId is not null", Integer.class)
                    .setParameter(1, project.id).getSingleResult();
            for (Row row : subtasks) {
                row.task.position = last;
                if (row.parentRow != null) {
                    row.task.parentId = row.parentRow.task.id;
                }
            }
            insertTasks(subtasks.stream().map(row -> row.task).toList());
        }

        // One entry and one notification per person, where single tasks would have one each.
        activity.record(project.organisationId, project.id, null, me.userId, "task.imported",
                "Imported " + count(plan.rows().size(), "task") + " from a CSV file"
                        + (plan.newPhases().isEmpty() ? "" : ", with " + count(plan.newPhases().size(), "new phase")));
        Map<Long, List<Task>> given = new LinkedHashMap<>();
        for (Row row : plan.rows()) {
            if (row.task.assigneeId != null) {
                given.computeIfAbsent(row.task.assigneeId, k -> new ArrayList<>()).add(row.task);
            }
        }
        tasks.notifyAssigned(me, project, given);
        planChanged.fire(new PlanChanged(project.id));
    }

    private static String count(int number, String what) {
        return number + " " + what + (number == 1 ? "" : "s");
    }

    private void insertPhases(Project project, List<PhasePlan> phases) {
        if (phases.isEmpty()) {
            return;
        }
        int first = em.createQuery("select coalesce(max(p.position), -1) + 1 from Phase p where p.projectId = ?1", Integer.class)
                .setParameter(1, project.id).getSingleResult();
        List<Long> ids = insert("insert into phases (project_id, name, position) values (?, ?, ?)", phases.size(), (statement, i) -> {
            statement.setLong(1, project.id);
            statement.setString(2, phases.get(i).name);
            statement.setInt(3, first + i);
        });
        for (int i = 0; i < phases.size(); i++) {
            phases.get(i).id = ids.get(i);
        }
    }

    private void insertTasks(List<Task> tasks) {
        List<Long> ids = insert("""
                insert into tasks (project_id, phase_id, parent_id, title, description, status, priority, estimate_hours,
                                   start_date, due_date, assignee_id, milestone, position, completed_at, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, tasks.size(), (statement, i) -> {
            Task task = tasks.get(i);
            statement.setLong(1, task.projectId);
            statement.setObject(2, task.phaseId, Types.BIGINT);
            statement.setObject(3, task.parentId, Types.BIGINT);
            statement.setString(4, task.title);
            statement.setString(5, task.description);
            statement.setString(6, task.status.name());
            statement.setString(7, task.priority.name());
            statement.setBigDecimal(8, task.estimateHours);
            statement.setObject(9, task.startDate, Types.DATE);
            statement.setObject(10, task.dueDate, Types.DATE);
            statement.setObject(11, task.assigneeId, Types.BIGINT);
            statement.setBoolean(12, task.milestone);
            statement.setInt(13, task.position);
            statement.setObject(14, utc(task.completedAt), Types.TIMESTAMP_WITH_TIMEZONE);
            statement.setObject(15, utc(task.createdAt), Types.TIMESTAMP_WITH_TIMEZONE);
            statement.setObject(16, utc(task.updatedAt), Types.TIMESTAMP_WITH_TIMEZONE);
        });
        for (int i = 0; i < tasks.size(); i++) {
            tasks.get(i).id = ids.get(i);
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** Sets the parameters of row {@code index}. */
    private interface Binder {
        void bind(PreparedStatement statement, int index) throws SQLException;
    }

    /** Inserts {@code count} rows in batches and gives their new ids, in the order of the rows. */
    private List<Long> insert(String sql, int count, Binder binder) {
        List<Long> ids = new ArrayList<>(count);
        em.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql, new String[]{"id"})) {
                for (int from = 0; from < count; from += BATCH) {
                    for (int i = from; i < Math.min(count, from + BATCH); i++) {
                        binder.bind(statement, i);
                        statement.addBatch();
                    }
                    statement.executeBatch();
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        while (keys.next()) {
                            ids.add(keys.getLong(1));
                        }
                    }
                }
            }
        });
        if (ids.size() != count) {
            throw new IllegalStateException("The database gave " + ids.size() + " keys for " + count + " new rows");
        }
        return ids;
    }
}
