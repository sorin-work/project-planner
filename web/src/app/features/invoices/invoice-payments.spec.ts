import { InvoiceSummary } from '../../core/models';
import {
  INVOICE_FILTERS, centsOf, dueChange, filterInvoices, filterOfParam, hasPayments, openTotals, paramOfFilter, paymentProblem,
} from './invoice-payments';

function invoice(id: number, extra: Partial<InvoiceSummary>): InvoiceSummary {
  return {
    id, kind: 'INVOICE', status: 'ISSUED', number: id, clientId: 5, clientName: 'Acme', periodFrom: '2026-02-01', periodTo: '2026-02-28',
    currency: 'EUR', totalCents: 10000, paidCents: 0, openCents: 0, toPayBackCents: 0, ...extra,
  };
}

const LIST = [
  invoice(1, { state: 'OPEN', openCents: 10000 }),
  invoice(2, { state: 'OVERDUE', openCents: 4000, paidCents: 6000 }),
  invoice(3, { state: 'PARTLY_PAID', openCents: 250, currency: 'CHF' }),
  invoice(4, { state: 'PAID', paidCents: 10000 }),
  invoice(5, { state: 'CANCELLED', toPayBackCents: 500, paidCents: 500 }),
  invoice(6, { kind: 'CREDIT_NOTE', totalCents: -10000 }),
  invoice(7, { status: 'DRAFT', number: undefined }),
];

describe('invoice payments', () => {
  it('keeps every filter in the address and falls back to all of them', () => {
    for (const { value } of INVOICE_FILTERS) {
      expect(filterOfParam(paramOfFilter(value))).toBe(value);
    }
    expect(paramOfFilter('ALL')).toBeNull();
    expect(paramOfFilter('PARTLY_PAID')).toBe('partly-paid');
    expect(filterOfParam('nonsense')).toBe('ALL');
  });

  it('narrows the list to a state or to the drafts', () => {
    const ids = (filter: Parameters<typeof filterInvoices>[1]) => filterInvoices(LIST, filter).map((i) => i.id);
    expect(ids('ALL')).toHaveLength(7);
    expect(ids('OVERDUE')).toEqual([2]);
    expect(ids('CANCELLED')).toEqual([5]);
    expect(ids('DRAFT')).toEqual([7]);
  });

  it('adds up what is open per currency, with the overdue part', () => {
    expect(openTotals(LIST)).toEqual([
      { currency: 'CHF', openCents: 250, overdueCents: 0 },
      { currency: 'EUR', openCents: 14000, overdueCents: 4000 },
    ]);
    expect(openTotals([])).toEqual([]);
  });

  it('turns a typed amount into cents without losing one', () => {
    expect(centsOf(19.99)).toBe(1999);
    expect(centsOf(1.1)).toBe(110);
    expect(centsOf(1234567.89)).toBe(123456789);
    expect(centsOf(1.005)).toBeNull();
    for (const none of [0, -1, NaN, null, undefined]) {
      expect(centsOf(none)).toBeNull();
    }
  });

  it('says why a payment can not be added', () => {
    expect(paymentProblem(60, 6000, '2026-03-02')).toBeNull();
    expect(paymentProblem(60.01, 6000, '2026-03-02')).toContain('more than');
    expect(paymentProblem(null, 6000, '2026-03-02')).toContain('above zero');
    expect(paymentProblem(60, 6000, '')).toContain('day');
  });

  it('only sends a due date that was changed', () => {
    expect(dueChange(undefined, '')).toEqual({});
    expect(dueChange('2026-03-02', '2026-03-02')).toEqual({});
    expect(dueChange('2026-03-02', '2026-03-05')).toEqual({ dueOn: '2026-03-05' });
    expect(dueChange('2026-03-02', '')).toEqual({ clearDueOn: true });
  });

  it('has payments on an issued invoice only', () => {
    expect(hasPayments({ kind: 'INVOICE', status: 'ISSUED' })).toBe(true);
    expect(hasPayments({ kind: 'INVOICE', status: 'DRAFT' })).toBe(false);
    expect(hasPayments({ kind: 'CREDIT_NOTE', status: 'ISSUED' })).toBe(false);
  });
});
