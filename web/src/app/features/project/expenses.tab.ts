import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Announcer } from '../../core/announcer';
import { AuthService } from '../../core/auth.service';
import { messageOf } from '../../core/errors';
import { ExpenseApi } from '../../core/expense.api';
import { Expense, ExpenseCategory, ExpenseInput } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { formatDate, today } from '../../shared/dates';
import { formatCents } from '../invoices/invoice-text';
import { downloadBlob } from '../reports/reports.page';
import { EXPENSE_CATEGORIES, EXPENSE_CATEGORY_LABELS, byDay, centsAsTyped, expenseProblem, expenseTotals, parseCents } from './expense-text';
import { ProjectStore } from './project.store';

/**
 * What the project cost apart from time. Members have their own expenses here and are told
 * no total, since that would be about their own only and read like the project's. Owners and
 * managers have everybody's, what they come to, and a CSV.
 */
@Component({
  selector: 'app-expenses-tab',
  imports: [FormsModule],
  template: `
    @if (!org.isTeam()) {
      <p class="muted">Expenses are for the team.</p>
    } @else {
      @if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
      <section class="card" aria-labelledby="ex-form">
        <h2 id="ex-form">{{ editing() ? 'Change an expense' : 'Add an expense' }}</h2>
        @if (finished()) {
          <p class="muted">This project is finished. Reopen it to add or change expenses.</p>
        } @else {
          <form class="form-grid" (ngSubmit)="save()">
            @if (org.canManage()) {
              @if (editing(); as e) {
                <p class="muted span-2">Spent by {{ e.userName }}.</p>
              } @else {
                <div class="field span-2"><label for="ex-who">Spent by</label>
                  <select id="ex-who" name="who" [(ngModel)]="userId">
                    @for (m of store.team(); track m.userId) { <option [ngValue]="m.userId">{{ m.name }}</option> }
                  </select></div>
              }
            }
            <div class="field"><label for="ex-date">Day</label>
              <input #first id="ex-date" name="date" type="date" [(ngModel)]="date" required /></div>
            <div class="field"><label for="ex-category">Category</label>
              <select id="ex-category" name="category" [(ngModel)]="category">
                @for (c of categories; track c) { <option [ngValue]="c">{{ labels[c] }}</option> }
              </select></div>
            <div class="field"><label for="ex-description">What it was for</label>
              <input id="ex-description" name="description" [(ngModel)]="description" maxlength="500" required /></div>
            <div class="field"><label for="ex-amount">Amount ({{ org.currency() }})</label>
              <input id="ex-amount" name="amount" inputmode="decimal" autocomplete="off" [(ngModel)]="amount" required /></div>
            <div class="field span-2"><label class="checkbox"><input type="checkbox" name="billable" [(ngModel)]="billable" /> Billable: it
              goes on the invoice and counts against the money budget</label></div>
            <div class="actions span-2">
              @if (editing()) { <button type="button" (click)="reset()">Cancel</button> }
              <button type="submit" class="primary" [disabled]="busy()">{{ editing() ? 'Save' : 'Add expense' }}</button>
            </div>
          </form>
        }
      </section>

      <section class="card" aria-labelledby="ex-list">
        <h2 id="ex-list" #list tabindex="-1">{{ org.canManage() ? 'Expenses' : 'Your expenses' }}</h2>
        @if (org.canManage() && expenses().length) {
          <p class="muted small">{{ money(totals().billable) }} billable, {{ money(totals().other) }} not billable.</p>
        }
        <div class="table-wrap">
          <table class="table">
            <thead><tr><th>Day</th>
              @if (org.canManage()) { <th>Spent by</th> }
              <th>Category</th><th>What it was for</th><th>Billable</th><th class="num">Amount</th><th><span class="sr-only">Actions</span></th></tr></thead>
            <tbody>
              @for (e of expenses(); track e.id) {
                <tr>
                  <td class="nowrap">{{ formatDate(e.date) }}</td>
                  @if (org.canManage()) { <td>{{ e.userName }}</td> }
                  <td>{{ labels[e.category] }}</td>
                  <td>{{ e.description }}</td>
                  <td>{{ e.billable ? 'Yes' : 'No' }}</td>
                  <td class="num">{{ money(e.amountCents) }}</td>
                  <td class="num nowrap">
                    @if (e.invoiced) {
                      <span class="muted small">On an invoice</span>
                    } @else {
                      @if (!finished()) {
                        <button type="button" class="link" (click)="edit(e)" [attr.aria-label]="'Change ' + e.description">Change</button>
                      }
                      <button type="button" class="link" (click)="remove(e)" [attr.aria-label]="'Delete ' + e.description">Delete</button>
                    }
                  </td>
                </tr>
              } @empty {
                <tr><td [attr.colspan]="org.canManage() ? 7 : 6" class="muted">{{ loaded() ? 'No expenses yet.' : 'Loading…' }}</td></tr>
              }
            </tbody>
          </table>
        </div>
      </section>

      @if (org.canManage()) {
        <section class="card" aria-labelledby="ex-csv">
          <h2 id="ex-csv">Download as CSV</h2>
          <form class="form-grid" (ngSubmit)="csv()">
            <div class="field"><label for="ex-from">From</label><input id="ex-from" name="from" type="date" [(ngModel)]="from" required /></div>
            <div class="field"><label for="ex-to">To</label><input id="ex-to" name="to" type="date" [(ngModel)]="to" required /></div>
            <div class="field span-2"><label class="checkbox"><input type="checkbox" name="all" [(ngModel)]="allProjects" /> Of all projects</label></div>
            <div class="actions span-2"><button type="submit" [disabled]="!from || !to">Download</button></div>
          </form>
        </section>
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ExpensesTab {
  protected readonly store = inject(ProjectStore);
  protected readonly org = inject(OrgContext);
  private readonly api = inject(ExpenseApi);
  private readonly auth = inject(AuthService);
  private readonly announcer = inject(Announcer);
  private readonly first = viewChild<ElementRef<HTMLInputElement>>('first');
  private readonly list = viewChild<ElementRef<HTMLElement>>('list');

  protected readonly expenses = signal<Expense[]>([]);
  protected readonly loaded = signal(false);
  protected readonly editing = signal<Expense | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly finished = computed(() => this.store.project()?.status === 'DONE');
  protected readonly totals = computed(() => expenseTotals(this.expenses()));

  protected userId: number | null = null;
  protected date = '';
  protected category: ExpenseCategory = 'OTHER';
  protected description = '';
  protected amount = '';
  protected billable = false;
  /** This month so far. */
  protected from = today().slice(0, 8) + '01';
  protected to = today();
  protected allProjects = false;

  protected readonly categories = EXPENSE_CATEGORIES;
  protected readonly labels = EXPENSE_CATEGORY_LABELS;
  protected readonly formatDate = formatDate;

  private readonly projectId = computed(() => this.store.project()?.id ?? null);

  constructor() {
    effect(() => {
      const id = this.projectId();
      const team = this.org.isTeam();
      untracked(() => {
        this.expenses.set([]);
        this.loaded.set(false);
        this.reset();
        if (id !== null && team) {
          this.load(id);
        }
      });
    });
  }

  protected money(cents: number): string {
    return formatCents(cents, this.org.currency());
  }

  /** An empty form for the next expense, on today and with the project's default for billable. */
  reset(): void {
    this.editing.set(null);
    this.userId = this.auth.user()?.id ?? null;
    this.date = today();
    this.category = 'OTHER';
    this.description = '';
    this.amount = '';
    this.billable = !!this.store.project()?.clientId;
  }

  edit(expense: Expense): void {
    this.error.set(null);
    this.editing.set(expense);
    this.date = expense.date;
    this.category = expense.category;
    this.description = expense.description;
    this.amount = centsAsTyped(expense.amountCents);
    this.billable = expense.billable;
    this.first()?.nativeElement.focus();
  }

  save(): void {
    const projectId = this.projectId();
    if (projectId === null || this.busy()) {
      return;
    }
    const problem = expenseProblem(this.date, this.description, this.amount);
    this.error.set(problem);
    const amountCents = parseCents(this.amount);
    if (problem || amountCents === null) {
      return;
    }
    const input: ExpenseInput = {
      date: this.date, category: this.category, description: this.description.trim(), amountCents, billable: this.billable,
    };
    const old = this.editing();
    if (!old && this.org.canManage() && this.userId !== null) {
      input.userId = this.userId;
    }
    this.busy.set(true);
    (old ? this.api.change(projectId, old.id, input) : this.api.add(projectId, input)).subscribe({
      next: (saved) => {
        this.busy.set(false);
        if (this.projectId() !== projectId) {
          return;
        }
        this.expenses.update((all) => [...all.filter((e) => e.id !== saved.id), saved].sort(byDay));
        this.announcer.announce(old ? 'Expense saved.' : 'Expense added.');
        this.reset();
        this.first()?.nativeElement.focus();
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.error.set(messageOf(err));
      },
    });
  }

  remove(expense: Expense): void {
    const projectId = this.projectId();
    if (projectId === null || !confirm(`Delete the expense "${expense.description}"?`)) {
      return;
    }
    this.error.set(null);
    this.api.delete(projectId, expense.id).subscribe({
      next: () => {
        this.expenses.update((all) => all.filter((e) => e.id !== expense.id));
        if (this.editing()?.id === expense.id) {
          this.reset();
        }
        this.announcer.announce('Expense deleted.');
        // The button that had the focus is gone with its row.
        this.list()?.nativeElement.focus();
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  csv(): void {
    const { from, to } = this;
    this.error.set(null);
    this.api.csv(this.org.id(), from, to, this.allProjects ? null : this.projectId()).subscribe({
      next: (blob) => downloadBlob(blob, `expenses-${from}-to-${to}.csv`),
      // The body of a failed download is a blob, so the API's own words are not at hand.
      error: () => this.error.set('The expenses could not be downloaded. The range has to run forwards and cover two years at most.'),
    });
  }

  private load(projectId: number): void {
    this.api.list(projectId).subscribe({
      next: (list) => {
        if (this.projectId() === projectId) {
          this.expenses.set(list);
          this.loaded.set(true);
        }
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }
}
