package com.projectplanner.task;

import com.projectplanner.auth.User;
import com.projectplanner.common.ApiException;
import com.projectplanner.project.Project;
import com.projectplanner.project.ProjectDtos.PhaseRequest;
import com.projectplanner.task.TaskDtos.CreateTaskRequest;
import com.projectplanner.task.TaskImportDtos.ImportMistake;
import com.projectplanner.task.TaskImportDtos.ImportRequest;
import com.projectplanner.task.TaskImportDtos.ImportRow;
import com.projectplanner.task.TaskImportDtos.ImportedRow;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static com.projectplanner.common.Text.blankToNull;

/**
 * What the rows of an import become, and what is wrong with them. It only reads what it is
 * given and writes nothing, so a dry run and the import itself ask the same question and get
 * the same answer.
 *
 * <p>A row is one {@link Task} that is not saved yet, made by the rules a single new task goes
 * by: the limits of {@link CreateTaskRequest}, {@link TaskService#draft} and
 * {@link TaskService#setDates}. What is added here is finding phases, parents and people by
 * their names.
 */
final class ImportPlan {

    /** The most characters of a cell that a message repeats. */
    private static final int MAX_QUOTED = 60;

    /** What the project has already. {@code phases} are in their order. */
    record Existing(List<PhaseFacts> phases, List<TaskFacts> tasks, List<Person> team) {
    }

    record PhaseFacts(long id, String name) {
    }

    record TaskFacts(long id, String title, Long parentId, Long phaseId) {
    }

    record Person(long userId, String name, String email) {
    }

    /** Where a task goes: a phase that is there, or one that is made. {@code id} is null until then. */
    static final class PhasePlan {
        final String name;
        Long id;

        PhasePlan(String name, Long id) {
            this.name = name;
            this.id = id;
        }
    }

    static final class Row {
        final int number;
        final ImportRow source;
        final Task task;
        PhasePlan phase;
        /** The parent when it is a row of the file. Its id is only known once it is saved. */
        Row parentRow;
        /** The parent when it is a task of the project. */
        TaskFacts parentTask;
        String parentTitle;
        Person assignee;
        final List<ImportMistake> mistakes = new ArrayList<>();

        Row(int number, ImportRow source, Task task) {
            this.number = number;
            this.source = source;
            this.task = task;
        }

        boolean isSubtask() {
            return blankToNull(source.parent()) != null;
        }

        void wrong(String field, String code, String message) {
            mistakes.add(new ImportMistake(field, code, message));
        }
    }

    /** A task that a parent's title can mean: a row of the file, or a task of the project. */
    private record Candidate(Row row, TaskFacts task) {
        boolean isSubtask() {
            return row != null ? row.isSubtask() : task.parentId() != null;
        }
    }

    private final Validator validator;
    private final boolean mayAddPhases;
    private final boolean leaveUnknownUnassigned;
    private final List<Row> rows = new ArrayList<>();
    private final List<PhasePlan> newPhases = new ArrayList<>();
    private final Map<Long, PhasePlan> phaseById = new HashMap<>();
    private final NameIndex<PhasePlan> phases = new NameIndex<>();
    private final NameIndex<Candidate> titles = new NameIndex<>();
    private final NameIndex<Person> names = new NameIndex<>();
    private final Map<String, Person> emails = new HashMap<>();

    /**
     * @param mayAddPhases whether the person who imports may add a phase to the project at all
     */
    ImportPlan(Project project, ImportRequest request, Existing existing, boolean mayAddPhases, Validator validator, Instant now) {
        this.validator = validator;
        this.mayAddPhases = mayAddPhases;
        this.leaveUnknownUnassigned = request.leaveUnknownUnassigned();
        for (PhaseFacts phase : existing.phases()) {
            PhasePlan plan = new PhasePlan(phase.name(), phase.id());
            phaseById.put(phase.id(), plan);
            phases.add(phase.name(), plan);
        }
        for (Person person : existing.team()) {
            names.add(person.name(), person);
            emails.put(User.normalizeEmail(person.email()), person);
        }
        for (ImportRow source : request.rows()) {
            Row row = draft(project, rows.size() + 1, source, now);
            rows.add(row);
            titles.add(row.task.title, new Candidate(row, null));
        }
        existing.tasks().forEach(task -> titles.add(task.title(), new Candidate(null, task)));

        for (Row row : rows) {
            findPhase(row);
            findParent(row);
            findAssignee(row);
        }
        // Once every row has its own phase: a parent can come later in the file than its subtasks.
        for (Row row : rows) {
            if (blankToNull(row.source.phase()) == null) {
                if (row.parentRow != null) {
                    row.phase = row.parentRow.phase;
                } else if (row.parentTask != null) {
                    row.phase = phaseById.get(row.parentTask.phaseId());
                }
            }
            row.mistakes.sort(Comparator.comparing(ImportMistake::field));
        }
    }

    List<Row> rows() {
        return rows;
    }

    List<PhasePlan> newPhases() {
        return newPhases;
    }

    boolean hasMistakes() {
        return rows.stream().anyMatch(row -> !row.mistakes.isEmpty());
    }

    List<ImportedRow> answer() {
        return rows.stream().map(row -> {
            Task task = row.task;
            return new ImportedRow(row.number, task.id, task.title, row.phase == null ? null : row.phase.name, row.parentTitle,
                    row.assignee == null ? null : row.assignee.userId(), row.assignee == null ? null : row.assignee.name(),
                    task.status, task.priority, task.estimateHours, task.startDate, task.dueDate, task.milestone, row.mistakes);
        }).toList();
    }

    private Row draft(Project project, int number, ImportRow source, Instant now) {
        CreateTaskRequest request = new CreateTaskRequest(source.title() == null ? "" : source.title(), source.description(), null, null,
                source.status(), source.priority(), source.estimateHours(), source.startDate(), source.dueDate(), null, source.milestone(), null);
        Row row = new Row(number, source, TaskService.draft(project, request, now));
        validator.validate(request).forEach(violation -> refused(row, violation.getPropertyPath().toString(), violation));
        try {
            TaskService.setDates(row.task, source.startDate(), source.dueDate());
        } catch (ApiException e) {
            row.wrong("dueDate", e.code(), e.getMessage());
        }
        return row;
    }

    private static void refused(Row row, String field, ConstraintViolation<?> violation) {
        String name = field.equals("estimateHours") ? "estimate" : field;
        row.wrong(field, "validation_failed", "The " + name + " " + violation.getMessage());
    }

    private void findPhase(Row row) {
        String name = blankToNull(row.source.phase());
        if (name == null) {
            return;
        }
        List<PhasePlan> found = phases.find(name);
        if (found.size() > 1) {
            row.wrong("phase", "ambiguous_phase", "The project has " + found.size() + " phases called " + quoted(name));
        } else if (found.size() == 1) {
            row.phase = found.getFirst();
        } else if (!mayAddPhases) {
            row.wrong("phase", "unknown_phase",
                    "The project has no phase called " + quoted(name) + ", and only owners and managers can add one");
        } else {
            var violations = validator.validateValue(PhaseRequest.class, "name", name);
            violations.forEach(violation -> refused(row, "phase", violation));
            if (violations.isEmpty()) {
                row.phase = new PhasePlan(name, null);
                newPhases.add(row.phase);
                phases.add(name, row.phase);
            }
        }
    }

    /**
     * Only a task at the top level can be a parent, so only those count when a title is there
     * more than once: a file with a "Review" under every task and one "Review" of its own is clear.
     */
    private void findParent(Row row) {
        if (!row.isSubtask()) {
            return;
        }
        String title = row.source.parent().trim();
        Predicate<Candidate> itself = candidate -> candidate.row() == row;
        List<Candidate> found = titles.find(title);
        List<Candidate> others = found.stream().filter(itself.negate()).toList();
        List<Candidate> parents = others.stream().filter(candidate -> !candidate.isSubtask()).toList();
        if (parents.size() == 1) {
            Candidate parent = parents.getFirst();
            if (parent.row() != null) {
                row.parentRow = parent.row();
                row.parentTitle = parent.row().task.title;
            } else {
                row.parentTask = parent.task();
                row.task.parentId = parent.task().id();
                row.parentTitle = parent.task().title();
            }
        } else if (parents.size() > 1) {
            row.wrong("parent", "ambiguous_parent", parents.size() + " tasks are called " + quoted(title) + where(parents)
                    + ", so it is not clear which one is meant");
        } else if (!others.isEmpty()) {
            row.wrong("parent", "nested_subtask", quoted(title) + " is a subtask itself, and subtasks can't have subtasks of their own");
        } else if (!found.isEmpty()) {
            row.wrong("parent", "own_parent", "A task can't be its own parent");
        } else {
            row.wrong("parent", "unknown_parent", "No task in the file or in the project is called " + quoted(title));
        }
    }

    private static String where(List<Candidate> candidates) {
        long inFile = candidates.stream().filter(candidate -> candidate.row() != null).count();
        return inFile == 0 ? " in the project" : inFile == candidates.size() ? " in the file" : ", in the file and in the project";
    }

    private void findAssignee(Row row) {
        String who = blankToNull(row.source.assignee());
        if (who == null) {
            return;
        }
        Person byEmail = emails.get(User.normalizeEmail(who));
        List<Person> found = byEmail != null ? List.of(byEmail) : names.find(who);
        if (found.size() == 1) {
            row.assignee = found.getFirst();
            row.task.assigneeId = row.assignee.userId();
        } else if (found.size() > 1) {
            row.wrong("assignee", "ambiguous_assignee",
                    found.size() + " people on the team are called " + quoted(who) + ". Use the email address");
        } else if (!leaveUnknownUnassigned) {
            row.wrong("assignee", "unknown_assignee", "Nobody on the team has the name or the email address " + quoted(who));
        }
    }

    private static String quoted(String text) {
        return '"' + (text.length() > MAX_QUOTED ? text.substring(0, MAX_QUOTED - 1) + "…" : text) + '"';
    }
}
