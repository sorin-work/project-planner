package com.projectplanner.expense;

/**
 * The expenses of a project have changed: one was added, changed or deleted. Fired inside
 * the transaction of the change, with the project's row locked ({@code Project.locked}).
 */
public record ExpensesChanged(long projectId) {
}
