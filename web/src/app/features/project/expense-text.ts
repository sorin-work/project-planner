import { Expense, ExpenseCategory } from '../../core/models';

export const EXPENSE_CATEGORY_LABELS: Record<ExpenseCategory, string> = {
  TRAVEL: 'Travel',
  ACCOMMODATION: 'Accommodation',
  MEALS: 'Meals',
  LICENCES: 'Photos, fonts and licences',
  SOFTWARE: 'Software',
  MATERIALS: 'Materials',
  SUPPLIERS: 'Suppliers',
  OTHER: 'Other',
};

export const EXPENSE_CATEGORIES = Object.keys(EXPENSE_CATEGORY_LABELS) as ExpenseCategory[];

/** The most one expense can be, in cents, as in the API. */
const MAX_CENTS = 100_000_000;

/**
 * "12", "12.5" or "12,50" as cents, worked out on the digits so that nothing is lost to
 * floating point. Null for anything else: "1,234" could be a thousand or one and a bit,
 * and is not guessed.
 */
export function parseCents(input: string): number | null {
  const match = /^(\d{1,9})(?:[.,](\d{1,2}))?$/.exec(input.trim());
  return match ? Number(match[1]) * 100 + Number((match[2] ?? '').padEnd(2, '0')) : null;
}

/** 1250 as "12.50", as it is typed into the form again. */
export function centsAsTyped(cents: number): string {
  return `${Math.floor(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}

/** What is wrong with a typed expense, or null. The API checks the same and has the last word. */
export function expenseProblem(date: string, description: string, amount: string): string | null {
  if (!date) {
    return 'Pick the day of the expense.';
  }
  if (!description.trim()) {
    return 'Say what it was for.';
  }
  const cents = parseCents(amount);
  if (cents === null) {
    return 'Type the amount as 12 or 12.50, without a thousands separator.';
  }
  if (cents === 0) {
    return 'The amount has to be more than zero.';
  }
  return cents > MAX_CENTS ? "The amount can't be more than a million." : null;
}

/** What the listed expenses come to, in cents. Only shown to who sees all of them. */
export function expenseTotals(expenses: Expense[]): { billable: number; other: number } {
  const sum = (billable: boolean) => expenses.filter((e) => e.billable === billable).reduce((total, e) => total + e.amountCents, 0);
  return { billable: sum(true), other: sum(false) };
}

/** Newest first, as the API lists them. */
export function byDay(a: Expense, b: Expense): number {
  return b.date.localeCompare(a.date) || b.id - a.id;
}
