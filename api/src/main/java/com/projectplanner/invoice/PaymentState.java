package com.projectplanner.invoice;

/** Where an issued invoice stands. It is worked out by {@link PaymentRule} and never stored. */
public enum PaymentState {
    /** Nothing was paid, and it is not past its due date. */
    OPEN,
    /** Something was paid but not all, and it is not past its due date. */
    PARTLY_PAID,
    /** Nothing is open. */
    PAID,
    /** Something is open past the due date, whether or not a part was paid. */
    OVERDUE,
    /** A credit note cancels it. */
    CANCELLED
}
