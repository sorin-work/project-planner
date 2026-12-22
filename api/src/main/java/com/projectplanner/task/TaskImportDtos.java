package com.projectplanner.task;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** What {@link TaskImporter} takes and answers. */
public final class TaskImportDtos {

    /** The most rows one import takes. */
    public static final int MAX_ROWS = 1000;

    private TaskImportDtos() {
    }

    public record ImportRequest(
            @NotEmpty @Size(max = MAX_ROWS) List<@NotNull ImportRow> rows,
            @Schema(description = "Only say what would be made and what is wrong. Nothing is written.") boolean dryRun,
            @Schema(description = "A row whose assignee is not on the team is imported without one, instead of being a mistake. A name that two people have stays a mistake.")
            boolean leaveUnknownUnassigned) {
    }

    /**
     * One row of the file. The values are typed, but the phase, the parent and the assignee are
     * named and not given by id. The limits are the ones of {@link TaskDtos.CreateTaskRequest},
     * and a row that is over one is a mistake of that row, not an error of the request.
     */
    @Schema(description = "The same limits hold as for a single task. A row that is over one is a mistake of the row, not an error of the request.")
    public record ImportRow(
            @Schema(description = "The only value a row needs.") String title,
            String description,
            @Schema(description = "The name of a phase. One that does not exist is made, for owners and managers.") String phase,
            @Schema(description = "The title of a top-level task, in this file (before or after the row) or in the project.") String parent,
            @Schema(description = "The email address or the full name of somebody on the team.") String assignee,
            TaskStatus status,
            Priority priority,
            BigDecimal estimateHours,
            LocalDate startDate,
            LocalDate dueDate,
            boolean milestone) {
    }

    /**
     * @param imported  false for a dry run and when a row has a mistake: nothing was written
     * @param newPhases the phases that are made, in the order they first appear
     */
    public record ImportResponse(
            @Schema(description = "Whether the tasks were made. False for a dry run, and when any row has a mistake: then nothing was written.") boolean imported,
            List<ImportedRow> rows,
            @Schema(description = "The names of the phases that do not exist yet and are made.") List<String> newPhases) {
    }

    /** What becomes of a row. With mistakes, the fields that are wrong are left out. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "What becomes of a row. A field without a value, or with a mistake, is left out.")
    public record ImportedRow(
            @Schema(description = "The place of the row in the request, counted from 1.") int row,
            @Schema(description = "Only once it is imported.") Long taskId,
            String title,
            @Schema(description = "A subtask without a phase of its own gets the one of its parent.") String phase,
            String parent,
            Long assigneeId,
            String assigneeName,
            TaskStatus status,
            Priority priority,
            BigDecimal estimateHours,
            LocalDate startDate,
            LocalDate dueDate,
            boolean milestone,
            List<ImportMistake> mistakes) {
    }

    public record ImportMistake(
            @Schema(description = "The field of the row that is wrong, named as in the request.") String field,
            @Schema(description = "Stable: validation_failed, invalid_dates, unknown_phase, ambiguous_phase, unknown_parent, ambiguous_parent, own_parent, nested_subtask, unknown_assignee or ambiguous_assignee.") String code,
            @Schema(description = "For people, in English. The wording may change.") String message) {
    }
}
