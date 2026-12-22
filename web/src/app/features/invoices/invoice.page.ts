import { ChangeDetectionStrategy, Component, computed, effect, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { map } from 'rxjs';
import { messageOf } from '../../core/errors';
import { InvoiceApi } from '../../core/invoice.api';
import { Invoice, InvoiceLine, InvoicePayment } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { Announce } from '../../shared/announce';
import { formatDate, formatRange, today } from '../../shared/dates';
import { downloadBlob } from '../reports/reports.page';
import { STATE_LABELS, centsOf, dueChange, hasPayments, paymentProblem } from './invoice-payments';
import { formatCents, invoiceActions, invoiceHours, invoiceTitle } from './invoice-text';

/**
 * One invoice. The paper part is what the browser prints, styled for paper by the print
 * rules in styles.css, which leave out everything else on the page. Every name on it is
 * text, never markup: the template interpolates and escapes it.
 */
@Component({
  selector: 'app-invoice-page',
  imports: [FormsModule, RouterLink, Announce],
  template: `
    <div class="page-header no-print">
      <h1><a routerLink="/invoices">Invoices</a> / {{ heading() }}</h1>
      @if (invoice(); as i) {
        <div class="actions">
          <button type="button" (click)="print()">Print</button>
          <button type="button" (click)="csv()">CSV</button>
          @if (actions().issue) {
            <button type="button" class="danger" (click)="remove()">Delete draft</button>
            <button type="button" class="primary" [disabled]="busy() || !i.lines.length" (click)="issue()">Issue</button>
          }
          @if (actions().credit) {
            <button type="button" class="danger" [disabled]="busy()" (click)="credit()">Cancel with a credit note</button>
          }
        </div>
      }
    </div>
    @if (error()) {
      <p class="alert error no-print" role="alert">{{ error() }}</p>
    }
    @if (invoice(); as i) {
      @if (i.leftOut?.length) {
        <p class="alert info no-print" role="status">
          Left out: @for (p of i.leftOut; track p.projectId) { {{ p.projectName }} ({{ p.reason }}){{ $last ? '.' : ', ' }} }
        </p>
      }
      @if (i.creditedById) {
        <p class="alert info">Cancelled by <a [routerLink]="['/invoices', i.creditedById]">credit note {{ i.creditedByNumber }}</a>.</p>
      }
      @if (i.creditsInvoiceId) {
        <p class="alert info">Cancels <a [routerLink]="['/invoices', i.creditsInvoiceId]">invoice {{ i.creditsInvoiceNumber }}</a>.</p>
      }
      @if (i.toPayBackCents) {
        <p class="alert info no-print">{{ money(i.toPayBackCents, i.currency) }} was paid on
          {{ i.creditsInvoiceId ? 'the cancelled invoice' : 'this invoice' }} and has to be paid back.</p>
      }
      @if (message()) {
        <p class="alert success no-print" role="status" [appAnnounce]="message()">{{ message() }}</p>
      }
      <article class="card invoice-paper">
        <header class="invoice-head">
          <div>
            <h2>{{ title(i) }}</h2>
            <p>To {{ i.clientName }}</p>
            <p class="muted small">For {{ formatRange(i.periodFrom, i.periodTo) }}
              @if (i.issuedOn) { · issued {{ formatDate(i.issuedOn) }} }</p>
            @if (i.dueOn) {
              <p>Due {{ formatDate(i.dueOn, '') }}</p>
            } @else if (i.paymentTermsDays !== undefined) {
              <p class="muted small no-print">{{ i.paymentTermsDays ? 'Due ' + i.paymentTermsDays + ' days after it is issued' : 'Due on the day it is issued' }}</p>
            }
          </div>
          <div class="right">
            <span class="stat-value">{{ money(i.totalCents, i.currency) }}</span>
            @if (i.state) {
              <p class="no-print"><span class="pill invoice-{{ i.state.toLowerCase() }}">{{ stateLabels[i.state] }}</span></p>
            }
          </div>
        </header>
        <table class="table invoice-lines">
          <thead><tr><th>Project</th><th>Description</th><th class="num">Hours</th><th class="num">Rate</th><th class="num">Amount</th>
            @if (actions().edit) { <th class="no-print"><span class="sr-only">Actions</span></th> }</tr></thead>
          <tbody>
            @for (l of i.lines; track l.id) {
              <tr>
                <td>{{ l.projectName }}</td>
                <td>
                  @if (actions().edit) {
                    <input class="no-print" [attr.aria-label]="'Description of line ' + (l.position + 1)" [ngModel]="l.description"
                      (change)="describe(l, $any($event.target).value)" maxlength="500" />
                    <span class="print-only">{{ l.description }}</span>
                  } @else {
                    {{ l.description }}
                  }
                  @if (l.kind === 'EXPENSE') { <span class="muted small nowrap"> (expense, {{ formatDate(l.date, '') }})</span> }
                </td>
                <td class="num">{{ l.minutes === undefined ? '' : hours(l.minutes) }}</td>
                <td class="num">{{ l.rateCents === undefined ? '' : money(l.rateCents, i.currency) }}</td>
                <td class="num">{{ money(l.amountCents, i.currency) }}</td>
                @if (actions().edit) {
                  <td class="no-print"><button type="button" class="small" (click)="removeLine(l)"
                    [attr.aria-label]="'Take line ' + (l.position + 1) + ' off'">Take off</button></td>
                }
              </tr>
            } @empty {
              <tr><td colspan="5" class="muted">No lines.</td></tr>
            }
          </tbody>
          <tfoot>
            <tr><th colspan="4" class="num">Subtotal</th><td class="num">{{ money(i.subtotalCents, i.currency) }}</td></tr>
            <tr><th colspan="4" class="num">Tax {{ i.taxRatePercent }}%</th><td class="num">{{ money(i.taxCents, i.currency) }}</td></tr>
            <tr><th colspan="4" class="num">Total</th><td class="num"><strong>{{ money(i.totalCents, i.currency) }}</strong></td></tr>
          </tfoot>
        </table>
        @if (i.notes && !actions().edit) {
          <p class="invoice-notes">{{ i.notes }}</p>
        }
      </article>
      @if (hasPayments(i)) {
        <section class="card no-print" aria-labelledby="payments-title">
          <h2 id="payments-title">Payments</h2>
          <p>{{ money(i.paidCents, i.currency) }} of {{ money(i.totalCents, i.currency) }} paid@if (i.openCents) {, {{ money(i.openCents, i.currency) }} open}.</p>
          @if (i.payments.length) {
            <div class="table-wrap">
              <table class="table">
                <thead><tr><th>Day</th><th class="num">Amount</th><th>Note</th><th>Added by</th><th><span class="sr-only">Actions</span></th></tr></thead>
                <tbody>
                  @for (p of i.payments; track p.id) {
                    <tr>
                      <td class="nowrap">{{ formatDate(p.paidOn) }}</td>
                      <td class="num">{{ money(p.amountCents, i.currency) }}</td>
                      <td>{{ p.note }}</td>
                      <td>{{ p.recordedByName }}</td>
                      <td class="actions-cell"><button type="button" class="link small danger" [disabled]="busy()" (click)="removePayment(p)"
                        [attr.aria-label]="'Remove the payment of ' + money(p.amountCents, i.currency) + ' on ' + formatDate(p.paidOn)">remove</button></td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
          @if (actions().pay) {
            <h3>Add a payment</h3>
            <form class="form-grid" (ngSubmit)="addPayment()">
              <div class="field"><label for="p-amount">Amount ({{ i.currency }})</label>
                <input id="p-amount" name="amount" type="number" min="0.01" step="0.01" [(ngModel)]="payAmount" required
                  [attr.aria-invalid]="payProblem() ? true : null" [attr.aria-describedby]="payProblem() ? 'p-problem' : null" /></div>
              <div class="field"><label for="p-day">Day it arrived</label>
                <input id="p-day" name="day" type="date" [(ngModel)]="payDay" required /></div>
              <div class="field span-2"><label for="p-note">Note</label>
                <input id="p-note" name="note" maxlength="500" [(ngModel)]="payNote" /></div>
              @if (payProblem()) {
                <p id="p-problem" class="field-error span-2" role="alert">{{ payProblem() }}</p>
              }
              <div class="actions span-2"><button type="submit" class="primary" [disabled]="busy()">Add payment</button></div>
            </form>
          }
          <p class="muted small">A payment is never changed. Remove a wrong one, which the activity remembers, and add it again.</p>
        </section>
      }
      @if (actions().edit) {
        <section class="card no-print">
          <h2>Draft</h2>
          <form class="form-grid" (ngSubmit)="save()">
            <div class="field"><label for="d-tax">Tax rate (%)</label>
              <input id="d-tax" name="tax" type="number" min="0" max="100" step="0.01" [(ngModel)]="taxRatePercent" /></div>
            <div class="field"><label for="d-due">Due date</label>
              <input id="d-due" name="due" type="date" aria-describedby="d-due-hint" [(ngModel)]="dueOn" />
              <p id="d-due-hint" class="muted small">Empty: by the payment terms, from the day it is issued.</p></div>
            <div class="field span-2"><label for="d-notes">Notes on the invoice</label>
              <textarea id="d-notes" name="notes" rows="3" maxlength="2000" [(ngModel)]="notes"></textarea></div>
            <div class="actions span-2"><button type="submit" [disabled]="busy()">Save</button></div>
          </form>
          <p class="muted small">A line of time is its hours at its rate, rounded once to the cent. The time report rounds every
            entry, so an invoice can differ from it by a cent or so per line.</p>
          <p class="muted small">Issuing gives the invoice the next number. After that it never changes: a mistake is corrected
            with a credit note, and the time and expenses can then be invoiced again.</p>
        </section>
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InvoicePage {
  private readonly api = inject(InvoiceApi);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  protected readonly org = inject(OrgContext);

  private readonly id = toSignal(this.route.paramMap.pipe(map((p) => Number(p.get('invoiceId')))), { initialValue: NaN });
  protected readonly invoice = signal<Invoice | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly actions = computed(() => {
    const i = this.invoice();
    return i ? invoiceActions(i) : { edit: false, issue: false, credit: false, pay: false };
  });
  protected readonly heading = computed(() => {
    const i = this.invoice();
    return i ? invoiceTitle(i) : '…';
  });
  protected taxRatePercent = 0;
  protected notes = '';
  protected dueOn = '';
  protected payAmount: number | null = null;
  protected payDay = today();
  protected payNote = '';
  protected readonly payProblem = signal<string | null>(null);
  protected readonly message = signal<string | null>(null);

  protected readonly title = invoiceTitle;
  protected readonly money = formatCents;
  protected readonly hours = invoiceHours;
  protected readonly formatRange = formatRange;
  protected readonly formatDate = formatDate;
  protected readonly stateLabels = STATE_LABELS;
  protected readonly hasPayments = hasPayments;

  constructor() {
    effect(() => {
      const orgId = this.org.orgId();
      const id = this.id();
      if (orgId === null || Number.isNaN(id)) {
        return;
      }
      this.invoice.set(null);
      this.message.set(null);
      this.error.set(null);
      this.api.get(orgId, id).subscribe({ next: (i) => this.show(i), error: (err: unknown) => this.error.set(messageOf(err)) });
    });
  }

  print(): void {
    window.print();
  }

  csv(): void {
    const i = this.invoice();
    if (!i) {
      return;
    }
    this.api.csv(this.org.id(), i.id).subscribe({
      next: (blob) => downloadBlob(blob, i.number ? `invoice-${i.number}.csv` : `invoice-draft-${i.id}.csv`),
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  describe(line: InvoiceLine, description: string): void {
    const text = description.trim();
    if (!text || text === line.description) {
      return;
    }
    this.run((orgId, id) => this.api.changeLine(orgId, id, line.id, text));
  }

  removeLine(line: InvoiceLine): void {
    this.run((orgId, id) => this.api.removeLine(orgId, id, line.id));
  }

  save(): void {
    const due = dueChange(this.invoice()?.dueOn, this.dueOn);
    this.run((orgId, id) => this.api.change(orgId, id, { taxRatePercent: this.taxRatePercent || 0, notes: this.notes, ...due }));
  }

  issue(): void {
    if (confirm('Issue this invoice? It gets the next number and can no longer be changed.')) {
      this.run((orgId, id) => this.api.issue(orgId, id));
    }
  }

  addPayment(): void {
    const i = this.invoice();
    if (!i) {
      return;
    }
    const problem = paymentProblem(this.payAmount, i.openCents, this.payDay);
    this.payProblem.set(problem);
    const amountCents = centsOf(this.payAmount);
    if (problem || amountCents === null) {
      return;
    }
    const note = this.payNote.trim() || undefined;
    this.run((orgId, id) => this.api.addPayment(orgId, id, { amountCents, paidOn: this.payDay, note }), 'Payment added.');
  }

  removePayment(payment: InvoicePayment): void {
    const i = this.invoice();
    if (i && confirm(`Remove the payment of ${formatCents(payment.amountCents, i.currency)}?`)) {
      this.run((orgId, id) => this.api.removePayment(orgId, id, payment.id), 'Payment removed.');
    }
  }

  credit(): void {
    const i = this.invoice();
    if (!i) {
      return;
    }
    const back = i.paidCents ? ` ${formatCents(i.paidCents, i.currency)} was paid on it and will have to be paid back.` : '';
    if (!confirm(`Cancel this invoice with a credit note? The credit note is issued at once.${back}`)) {
      return;
    }
    this.busy.set(true);
    this.api.credit(this.org.id(), i.id).subscribe({
      next: (note) => {
        this.busy.set(false);
        void this.router.navigate(['/invoices', note.id]);
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.error.set(messageOf(err));
      },
    });
  }

  remove(): void {
    const i = this.invoice();
    if (!i || !confirm('Delete this draft? Its time and expenses can be invoiced again.')) {
      return;
    }
    this.api.delete(this.org.id(), i.id).subscribe({
      next: () => void this.router.navigate(['/invoices']),
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  private run(request: (orgId: number, id: number) => ReturnType<InvoiceApi['get']>, done: string | null = null): void {
    const i = this.invoice();
    if (!i || this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.message.set(null);
    request(this.org.id(), i.id).subscribe({
      next: (updated) => {
        this.busy.set(false);
        this.show(updated);
        this.message.set(done);
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.error.set(messageOf(err));
      },
    });
  }

  private show(invoice: Invoice): void {
    this.invoice.set(invoice);
    this.taxRatePercent = invoice.taxRatePercent;
    this.notes = invoice.notes ?? '';
    this.dueOn = invoice.dueOn ?? '';
    // The rest is what usually arrives.
    this.payAmount = invoice.openCents ? invoice.openCents / 100 : null;
    this.payDay = today();
    this.payNote = '';
    this.payProblem.set(null);
  }
}
