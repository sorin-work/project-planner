import { Invoice, InvoiceSummary, PaymentState } from '../../core/models';

export const STATE_LABELS: Record<PaymentState, string> = {
  OPEN: 'Open',
  PARTLY_PAID: 'Partly paid',
  PAID: 'Paid',
  OVERDUE: 'Overdue',
  CANCELLED: 'Cancelled',
};

/** What the list can be narrowed to: everything, the drafts, or one state. */
export type InvoiceFilter = 'ALL' | 'DRAFT' | PaymentState;

export const INVOICE_FILTERS: { value: InvoiceFilter; label: string }[] = [
  { value: 'ALL', label: 'All' },
  { value: 'DRAFT', label: 'Drafts' },
  { value: 'OPEN', label: STATE_LABELS.OPEN },
  { value: 'PARTLY_PAID', label: STATE_LABELS.PARTLY_PAID },
  { value: 'OVERDUE', label: STATE_LABELS.OVERDUE },
  { value: 'PAID', label: STATE_LABELS.PAID },
  { value: 'CANCELLED', label: STATE_LABELS.CANCELLED },
];

/** The filter named in ?state=, such as "partly-paid". Anything else is all of them. */
export function filterOfParam(param: string | null): InvoiceFilter {
  return INVOICE_FILTERS.find((f) => paramOfFilter(f.value) === param)?.value ?? 'ALL';
}

/** What stands in the address for a filter. Nothing for all of them. */
export function paramOfFilter(filter: InvoiceFilter): string | null {
  return filter === 'ALL' ? null : filter.toLowerCase().replace('_', '-');
}

export function filterInvoices(invoices: InvoiceSummary[], filter: InvoiceFilter): InvoiceSummary[] {
  if (filter === 'ALL') {
    return invoices;
  }
  return invoices.filter((i) => (filter === 'DRAFT' ? i.status === 'DRAFT' : i.state === filter));
}

export interface OpenTotal {
  currency: string;
  openCents: number;
  /** The part of it that is overdue. */
  overdueCents: number;
}

/** What is open in total, per currency: an organisation that changed its currency has invoices in both. */
export function openTotals(invoices: InvoiceSummary[]): OpenTotal[] {
  const totals = new Map<string, OpenTotal>();
  for (const i of invoices) {
    if (i.openCents > 0) {
      const total = totals.get(i.currency) ?? { currency: i.currency, openCents: 0, overdueCents: 0 };
      total.openCents += i.openCents;
      total.overdueCents += i.state === 'OVERDUE' ? i.openCents : 0;
      totals.set(i.currency, total);
    }
  }
  return [...totals.values()].sort((a, b) => a.currency.localeCompare(b.currency));
}

/** A typed amount in cents, or null when it is no amount of whole cents above zero. */
export function centsOf(amount: number | null | undefined): number | null {
  if (typeof amount !== 'number' || !Number.isFinite(amount)) {
    return null;
  }
  const cents = Math.round(amount * 100);
  return cents > 0 && Math.abs(amount * 100 - cents) < 1e-4 ? cents : null;
}

/** Why a payment can't be added, or null when it can. The API has the last word. */
export function paymentProblem(amount: number | null | undefined, openCents: number, paidOn: string): string | null {
  const cents = centsOf(amount);
  if (cents === null) {
    return 'Type an amount above zero, with two decimals at most.';
  }
  if (cents > openCents) {
    return 'That is more than what is still open.';
  }
  return paidOn ? null : 'Choose the day the money arrived.';
}

/**
 * The due date in a change of a draft: only when it was changed, since a date that was typed
 * weeks ago and has passed would be refused with every other change.
 */
export function dueChange(before: string | undefined, after: string): { dueOn?: string; clearDueOn?: boolean } {
  if (after === (before ?? '')) {
    return {};
  }
  return after ? { dueOn: after } : { clearDueOn: true };
}

/** Whether the page has a payments part: an issued invoice, but not a credit note. */
export function hasPayments(invoice: Pick<Invoice, 'kind' | 'status'>): boolean {
  return invoice.kind === 'INVOICE' && invoice.status === 'ISSUED';
}
