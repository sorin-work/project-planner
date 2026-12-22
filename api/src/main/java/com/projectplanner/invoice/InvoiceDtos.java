package com.projectplanner.invoice;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.projectplanner.common.ApiDocs;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class InvoiceDtos {

    private InvoiceDtos() {
    }

    /** A draft for a client and a period. Without groupBy the lines are per project and task. */
    public record DraftRequest(@NotNull Long clientId, @NotNull LocalDate from, @NotNull LocalDate to, InvoiceGrouping groupBy,
                               @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal taxRatePercent,
                               @Size(max = 2000) String notes) {
    }

    /** Changes to a draft. Only the fields that are sent change. */
    public record DraftChange(@DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal taxRatePercent,
                              @Size(max = 2000) String notes,
                              @Schema(description = "The due date, today or later and within a year. Without one, the payment terms"
                                      + " of the client or the organisation decide when the draft is issued.") LocalDate dueOn,
                              @Schema(description = ApiDocs.CLEARS) boolean clearDueOn) {
    }

    /** Money that arrived, in cents of the invoice's currency. */
    public record PaymentRequest(@NotNull @Min(1) Long amountCents, @NotNull LocalDate paidOn, @Size(max = 500) String note) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PaymentResponse(long id, long amountCents, LocalDate paidOn, String note,
                                  @Schema(description = "Who added it.") String recordedByName, Instant createdAt) {
    }

    public record LineChange(@NotBlank @Size(max = 500) String description) {
    }

    /** A line of time has minutes and a rate. An expense has a date, and neither of them. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LineResponse(long id, int position, InvoiceLineKind kind, Long projectId, String projectName, String taskTitle,
                               String personName, String description, LocalDate date, Integer minutes, Long rateCents,
                               long amountCents) {

        static LineResponse of(InvoiceLine l) {
            boolean time = l.kind == InvoiceLineKind.TIME;
            return new LineResponse(l.id, l.position, l.kind, l.projectId, l.projectName, l.taskTitle, l.personName, l.description,
                    l.spentOn, time ? l.minutes : null, time ? l.rateCents : null, l.amountCents);
        }
    }

    /** A project of the client and period that is left out of a draft, and why. */
    public record LeftOut(long projectId, String projectName, String reason) {
    }

    /**
     * Amounts are in cents of {@code currency}. {@code number} is there once the invoice is
     * issued. A credit note names the invoice it cancels; an invoice that was cancelled names
     * its credit note.
     *
     * @param issuedOn         the day it was issued, in the organisation's time zone
     * @param dueOn            fixed when it is issued; on a draft only there when somebody typed it
     * @param paymentTermsDays on a draft without a due date, the terms that would give it one if it were issued now
     * @param state            for an issued invoice, not for a draft or a credit note. Past its due date and paid in part is OVERDUE.
     * @param toPayBackCents   what was paid on an invoice that was cancelled. A credit note has the amount of the invoice it cancels.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InvoiceResponse(long id, InvoiceKind kind, InvoiceStatus status, Integer number, long clientId,
                                  String clientName, LocalDate periodFrom, LocalDate periodTo, String currency,
                                  InvoiceGrouping groupBy, BigDecimal taxRatePercent, long subtotalCents, long taxCents,
                                  long totalCents, String notes, Instant createdAt, Instant issuedAt, Long creditsInvoiceId,
                                  Integer creditsInvoiceNumber, Long creditedById, Integer creditedByNumber,
                                  List<LineResponse> lines, List<LeftOut> leftOut, LocalDate issuedOn, LocalDate dueOn,
                                  Integer paymentTermsDays, PaymentState state, long paidCents, long openCents,
                                  long toPayBackCents, List<PaymentResponse> payments) {
    }

    /** One row of the list, without its lines. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record InvoiceSummary(long id, InvoiceKind kind, InvoiceStatus status, Integer number, long clientId,
                                 String clientName, LocalDate periodFrom, LocalDate periodTo, String currency, long totalCents,
                                 Instant issuedAt, Long creditsInvoiceId, Long creditedById, LocalDate dueOn,
                                 PaymentState state, long paidCents, long openCents, long toPayBackCents) {
    }
}
