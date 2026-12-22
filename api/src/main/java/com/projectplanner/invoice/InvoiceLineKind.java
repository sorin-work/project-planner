package com.projectplanner.invoice;

/** What a line of an invoice is for: hours at a rate, or one expense with a day and an amount. */
public enum InvoiceLineKind {
    TIME,
    EXPENSE
}
