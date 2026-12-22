package com.projectplanner.expense;

/** What an expense was for. A short list on purpose: the description says the rest. */
public enum ExpenseCategory {
    TRAVEL,
    ACCOMMODATION,
    MEALS,
    /** Stock photos, fonts, music. */
    LICENCES,
    SOFTWARE,
    MATERIALS,
    /** Somebody outside the team who did a part of the work: a printer, a translator. */
    SUPPLIERS,
    OTHER
}
