package com.projectplanner.label;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

public final class LabelDtos {

    private LabelDtos() {
    }

    public record LabelRequest(@NotBlank @Size(max = 40) String name, @NotNull LabelColor color) {
    }

    public record LabelResponse(long id, String name, LabelColor color,
                                @Schema(description = "On how many tasks the label is, in all projects.") long taskCount) {
    }

    /** A label as a task carries it. */
    public record TaskLabelResponse(long id, String name, LabelColor color) {
    }
}
