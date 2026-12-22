package com.projectplanner.expense;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

import java.time.LocalDate;

public final class ExpenseDtos {

    /** A million, in cents. More than that is a typo. */
    static final long MAX_CENTS = 100_000_000;

    private ExpenseDtos() {
    }

    public record ExpenseRequest(
            @NotNull LocalDate date,
            @NotNull ExpenseCategory category,
            @NotBlank @Size(max = 500) String description,
            @Schema(description = "In cents of the organisation's currency.")
            @NotNull @Min(value = 1, message = "must be more than zero") @Max(value = MAX_CENTS, message = "can't be more than a million") Long amountCents,
            @Schema(description = "Left out, a new expense is billable when the project has a client, and a changed one stays as it is.") Boolean billable,
            @Schema(description = "Whose expense it is, for owners and managers. Only read when an expense is added. Left out, it is your own.") Long userId) {
    }

    /** {@code invoiced}: it is on an invoice or a draft, and can't be changed or deleted. */
    public record ExpenseResponse(long id, long projectId, long userId, String userName, LocalDate date, ExpenseCategory category,
                                  String description, long amountCents, boolean billable, boolean invoiced) {
    }
}
