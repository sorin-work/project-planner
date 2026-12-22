package com.projectplanner.invoice;

import java.time.LocalDate;

/**
 * What an issued invoice's payments make of it. Amounts are in cents.
 *
 * <p>An invoice has one state. A credit note comes first: a cancelled invoice asks for nothing,
 * whatever was paid. Then whether anything is open, since a paid invoice is never late. An
 * invoice that is past its due date and paid in part is overdue: that is what somebody has to
 * act on, and the amount that was paid is shown next to it.
 */
public final class PaymentRule {

    /** The longest payment terms, in days. */
    public static final int MAX_TERMS_DAYS = 365;

    private PaymentRule() {
    }

    public static PaymentState state(long totalCents, long paidCents, LocalDate dueOn, boolean cancelled, LocalDate today) {
        if (cancelled) {
            return PaymentState.CANCELLED;
        }
        if (paidCents >= totalCents) {
            return PaymentState.PAID;
        }
        if (dueOn != null && dueOn.isBefore(today)) {
            return PaymentState.OVERDUE;
        }
        return paidCents > 0 ? PaymentState.PARTLY_PAID : PaymentState.OPEN;
    }

    /** What is still to be paid. Nothing on a cancelled invoice. */
    public static long open(long totalCents, long paidCents, boolean cancelled) {
        return cancelled ? 0 : Math.max(0, totalCents - paidCents);
    }

    /** What the client gets back: everything they paid on an invoice that was cancelled. */
    public static long toPayBack(long paidCents, boolean cancelled) {
        return cancelled ? paidCents : 0;
    }

    /** The terms that hold for a client: their own, or else the organisation's. Null is none. */
    public static Integer terms(Integer ofOrganisation, Integer ofClient) {
        return ofClient != null ? ofClient : ofOrganisation;
    }

    /** The due date of an invoice issued on a day. Without terms there is none. */
    public static LocalDate dueOn(LocalDate issuedOn, Integer termsDays) {
        return termsDays == null ? null : issuedOn.plusDays(termsDays);
    }
}
