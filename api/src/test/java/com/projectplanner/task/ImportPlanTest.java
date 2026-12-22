package com.projectplanner.task;

import com.projectplanner.project.Project;
import com.projectplanner.task.ImportPlan.Existing;
import com.projectplanner.task.ImportPlan.Person;
import com.projectplanner.task.ImportPlan.PhaseFacts;
import com.projectplanner.task.ImportPlan.TaskFacts;
import com.projectplanner.task.TaskImportDtos.ImportMistake;
import com.projectplanner.task.TaskImportDtos.ImportRequest;
import com.projectplanner.task.TaskImportDtos.ImportRow;
import com.projectplanner.task.TaskImportDtos.ImportedRow;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

class ImportPlanTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
    private static final Instant NOW = Instant.parse("2026-03-02T09:00:00Z");
    private static final Existing NOTHING = new Existing(List.of(), List.of(), List.of());
    private static final List<Person> TEAM = List.of(
            new Person(1, "Lena Novak", "lena@example.com"),
            new Person(2, "Tom Becker", "tom@example.com"),
            new Person(3, "Tom Becker", "tom.b@example.com"));

    private static ImportRow row(String title) {
        return row(title, null, null, null);
    }

    private static ImportRow row(String title, String phase, String parent, String assignee) {
        return new ImportRow(title, null, phase, parent, assignee, null, null, null, null, null, false);
    }

    private static ImportPlan plan(Existing existing, ImportRow... rows) {
        return plan(existing, true, false, rows);
    }

    private static ImportPlan plan(Existing existing, boolean mayAddPhases, boolean leaveUnknown, ImportRow... rows) {
        Project project = new Project();
        project.id = 9L;
        return new ImportPlan(project, new ImportRequest(List.of(rows), true, leaveUnknown), existing, mayAddPhases, VALIDATOR, NOW);
    }

    /** The codes of all mistakes as "row field code". */
    private static List<String> mistakes(ImportPlan plan) {
        return plan.answer().stream().flatMap(row -> row.mistakes().stream()
                .map(m -> row.row() + " " + m.field() + " " + m.code())).toList();
    }

    @Test
    void aRowNeedsNothingButATitleAndGetsWhatASingleNewTaskGets() {
        ImportedRow made = plan(NOTHING, row("  Write the brief ")).answer().getFirst();

        assertThat(made.title()).isEqualTo("Write the brief");
        assertThat(made.status()).isEqualTo(TaskStatus.TODO);
        assertThat(made.priority()).isEqualTo(Priority.MEDIUM);
        assertThat(made.mistakes()).isEmpty();
    }

    @Test
    void theLimitsAreTheOnesOfASingleTask() {
        ImportPlan plan = plan(NOTHING,
                row(" "),
                row(null),
                row("x".repeat(201)),
                new ImportRow("a", "d".repeat(10_001), "p".repeat(121), null, null, null, null, new BigDecimal("10001"), null, null, false),
                new ImportRow("b", null, null, null, null, null, null, new BigDecimal("-1"),
                        LocalDate.parse("2026-03-05"), LocalDate.parse("2026-03-04"), false));

        assertThat(mistakes(plan)).containsExactly(
                "1 title validation_failed", "2 title validation_failed", "3 title validation_failed",
                "4 description validation_failed", "4 estimateHours validation_failed", "4 phase validation_failed",
                "5 dueDate invalid_dates", "5 estimateHours validation_failed");
        assertThat(plan.newPhases()).isEmpty();
    }

    @Test
    void aMilestoneIsOneDayAndSomethingDoneIsFinished() {
        ImportPlan plan = plan(NOTHING, new ImportRow("Launch", null, null, null, null, TaskStatus.DONE, null, null,
                LocalDate.parse("2026-03-05"), LocalDate.parse("2026-03-04"), true));

        ImportedRow launch = plan.answer().getFirst();
        assertThat(launch.mistakes()).isEmpty();
        assertThat(List.of(launch.startDate(), launch.dueDate())).containsOnly(LocalDate.parse("2026-03-04"));
        assertThat(plan.rows().getFirst().task.completedAt).isEqualTo(NOW);
    }

    @Test
    void phasesAreFoundByNameAndMadeOnceWhenTheyAreNew() {
        Existing existing = new Existing(List.of(new PhaseFacts(5, "Design"), new PhaseFacts(6, "Test"), new PhaseFacts(7, "Test")), List.of(), List.of());
        ImportPlan plan = plan(existing, row("a", "design", null, null), row("b", "Build", null, null), row("c", "Launch", null, null),
                row("d", " build", null, null), row("e", "Test", null, null));

        assertThat(plan.answer()).extracting(ImportedRow::phase).containsExactly("Design", "Build", "Launch", "Build", null);
        assertThat(plan.newPhases()).extracting(phase -> phase.name).containsExactly("Build", "Launch");
        assertThat(plan.rows().getFirst().phase.id).isEqualTo(5);
        assertThat(mistakes(plan)).containsExactly("5 phase ambiguous_phase");
    }

    @Test
    void somebodyWhoMayNotAddPhasesOnlyUsesTheOnesThatAreThere() {
        Existing existing = new Existing(List.of(new PhaseFacts(5, "Design")), List.of(), List.of());
        ImportPlan plan = plan(existing, false, false, row("a", "Design", null, null), row("b", "Build", null, null));

        assertThat(mistakes(plan)).containsExactly("2 phase unknown_phase");
        assertThat(plan.newPhases()).isEmpty();
    }

    @Test
    void aParentIsFoundInTheFileBeforeOrAfterTheRowAndInTheProject() {
        Existing existing = new Existing(List.of(new PhaseFacts(5, "Design")), List.of(new TaskFacts(40, "Website", null, 5L)), List.of());
        ImportPlan plan = plan(existing,
                row("Contact form", null, "Shop", null),
                row("Shop", "Build", null, null),
                row("Basket", null, "shop", null),
                row("Texts", null, "Website", null),
                row("Own phase", "Later", "Shop", null));

        assertThat(mistakes(plan)).isEmpty();
        assertThat(plan.answer()).extracting(ImportedRow::parent, ImportedRow::phase).containsExactly(
                // A subtask without a phase gets its parent's, also when the parent comes later.
                tuple("Shop", "Build"), tuple(null, "Build"), tuple("Shop", "Build"), tuple("Website", "Design"), tuple("Shop", "Later"));
        assertThat(plan.rows().get(0).parentRow).isSameAs(plan.rows().get(1));
        assertThat(plan.rows().get(3).task.parentId).isEqualTo(40);
    }

    @Test
    void parentsThatCanNotBeAreMistakesThatSayWhy() {
        Existing existing = new Existing(List.of(), List.of(
                new TaskFacts(40, "Website", null, null), new TaskFacts(41, "Texts", 40L, null), new TaskFacts(42, "Shop", null, null)), List.of());
        ImportPlan plan = plan(existing,
                row("Alone", null, "Alone", null),
                row("Child", null, "Website", null),
                row("Grandchild", null, "Child", null),
                row("Under a subtask", null, "Texts", null),
                row("Nowhere", null, "Nothing like it", null),
                row("Twin", null, null, null),
                row("Twin", null, null, null),
                row("Of a twin", null, "Twin", null),
                row("Shop", null, null, null),
                row("In the shop", null, "Shop", null));

        assertThat(mistakes(plan)).containsExactly("1 parent own_parent", "3 parent nested_subtask", "4 parent nested_subtask",
                "5 parent unknown_parent", "8 parent ambiguous_parent", "10 parent ambiguous_parent");
        assertThat(plan.answer().get(7).mistakes()).extracting(ImportMistake::message)
                .containsExactly("2 tasks are called \"Twin\" in the file, so it is not clear which one is meant");
        assertThat(plan.answer().get(9).mistakes().getFirst().message()).contains(", in the file and in the project");
    }

    @Test
    void twoRowsThatAreEachOthersParentAreBothSubtasks() {
        assertThat(mistakes(plan(NOTHING, row("a", null, "b", null), row("b", null, "a", null))))
                .containsExactly("1 parent nested_subtask", "2 parent nested_subtask");
    }

    @Test
    void onlyTasksThatCanBeAParentCountWhenATitleIsThereMoreThanOnce() {
        // "Review" is under every task, as in most plans, and once at the top.
        ImportPlan plan = plan(NOTHING, row("Shop"), row("Review", null, "Shop", null), row("Review"), row("Notes", null, "Review", null),
                // And a subtask may be called like the task it belongs to.
                row("Shop", null, "Shop", null));

        assertThat(mistakes(plan)).isEmpty();
        assertThat(plan.rows().get(3).parentRow).isSameAs(plan.rows().get(2));
        assertThat(plan.rows().get(4).parentRow).isSameAs(plan.rows().getFirst());
    }

    @Test
    void theExactTitleWinsOverOneInAnotherCase() {
        ImportPlan plan = plan(NOTHING, row("QA"), row("Qa"), row("a", null, "Qa", null), row("b", null, "qa", null));

        assertThat(plan.rows().get(2).parentRow).isSameAs(plan.rows().get(1));
        assertThat(mistakes(plan)).containsExactly("4 parent ambiguous_parent");
    }

    @Test
    void peopleAreFoundByEmailOrByAFullNameThatOnlyOneOfThemHas() {
        Existing existing = new Existing(List.of(), List.of(), TEAM);
        ImportPlan plan = plan(existing, row("a", null, null, " Lena@Example.com "), row("b", null, null, "lena novak"),
                row("c", null, null, "Tom Becker"), row("d", null, null, "Lena"), row("e", null, null, "tom.b@example.com"));

        assertThat(plan.answer()).extracting(ImportedRow::assigneeId).containsExactly(1L, 1L, null, null, 3L);
        assertThat(mistakes(plan)).containsExactly("3 assignee ambiguous_assignee", "4 assignee unknown_assignee");
    }

    @Test
    void unknownPeopleCanBeLeftOutButANameOfTwoPeopleStaysAMistake() {
        Existing existing = new Existing(List.of(), List.of(), TEAM);
        ImportPlan plan = plan(existing, true, true, row("a", null, null, "Somebody Else"), row("b", null, null, "Tom Becker"));

        assertThat(plan.answer().getFirst().assigneeId()).isNull();
        assertThat(mistakes(plan)).containsExactly("2 assignee ambiguous_assignee");
    }

    @Test
    void aMessageRepeatsOnlyTheStartOfALongCell() {
        ImportMistake mistake = plan(NOTHING, row("a", null, "p".repeat(5000), null)).answer().getFirst().mistakes().getFirst();

        assertThat(mistake.message()).hasSizeLessThan(150).contains("…");
    }
}
