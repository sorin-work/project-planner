import { Expense } from '../../core/models';
import { byDay, centsAsTyped, expenseProblem, expenseTotals, parseCents } from './expense-text';

const expense = (id: number, date: string, amountCents: number, billable: boolean) => ({ id, date, amountCents, billable }) as Expense;

describe('expense text', () => {
  it('reads an amount to the cent and guesses nothing', () => {
    expect(parseCents('12')).toBe(1200);
    expect(parseCents(' 12.5 ')).toBe(1250);
    expect(parseCents('12,05')).toBe(1205);
    // 1.1 * 100 and 4.35 * 100 are not whole numbers in floating point.
    expect(parseCents('1.10')).toBe(110);
    expect(parseCents('4.35')).toBe(435);
    for (const text of ['', '1,234', '1.234', '1,234.50', '-5', '12 EUR', '.5', '1e3', '12.']) {
      expect(parseCents(text), text).toBeNull();
    }
  });

  it('writes an amount the way it reads it', () => {
    for (const cents of [1, 10, 435, 1200, 99_999_999]) {
      expect(parseCents(centsAsTyped(cents))).toBe(cents);
    }
    expect(centsAsTyped(1205)).toBe('12.05');
  });

  it('says what is wrong before it is sent', () => {
    expect(expenseProblem('', 'Fonts', '12')).toContain('day');
    expect(expenseProblem('2026-03-02', '  ', '12')).toContain('what it was for');
    expect(expenseProblem('2026-03-02', 'Fonts', '1,234')).toContain('12.50');
    expect(expenseProblem('2026-03-02', 'Fonts', '0.00')).toContain('more than zero');
    expect(expenseProblem('2026-03-02', 'Fonts', '1000000.01')).toContain('million');
    expect(expenseProblem('2026-03-02', 'Fonts', '1000000')).toBeNull();
  });

  it('adds up what is billable and what is not, and sorts by day', () => {
    const all = [expense(1, '2026-03-01', 10, true), expense(2, '2026-03-02', 20, false), expense(3, '2026-03-01', 30, true)];
    expect(expenseTotals(all)).toEqual({ billable: 40, other: 20 });
    expect([...all].sort(byDay).map((e) => e.id)).toEqual([2, 3, 1]);
  });
});
