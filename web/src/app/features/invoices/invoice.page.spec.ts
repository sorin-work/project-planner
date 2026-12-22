import { Router } from '@angular/router';
import { TestBed } from '@angular/core/testing';
import { expectNoAxeViolations } from '../../../testing/axe';
import { FakeRoute } from '../../../testing/fake-api';
import { INVOICE } from '../../../testing/fixtures';
import { renderPage } from '../../../testing/render-page';
import { Invoice } from '../../core/models';

/** Waits for the answer of a click, which the fake API gives a moment later. */
const later = () => new Promise((resolve) => setTimeout(resolve, 30));

function answers(invoice: Invoice): FakeRoute {
  return { path: /^\/orgs\/3\/invoices\/71$/, body: invoice };
}

describe('the payments of an invoice', () => {
  afterEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
  });

  async function open(overrides: FakeRoute[] = []) {
    const sent: { method: string; url: string; body: unknown }[] = [];
    const { harness } = await renderPage('/invoices/71', true, sent, overrides);
    const el = harness.fixture.nativeElement as HTMLElement;
    const settle = async () => {
      await later();
      harness.fixture.detectChanges();
      await harness.fixture.whenStable();
    };
    const type = (id: string, value: string) => {
      const input = el.querySelector<HTMLInputElement>(`#${id}`)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    return { el, sent, settle, type, submit: () => el.querySelector('#p-amount')!.closest('form')!.dispatchEvent(new Event('submit')) };
  }

  it('shows the state, the due date with its year, and the rest filled in', async () => {
    const { el } = await open();
    expect(el.querySelector('.invoice-head')!.textContent).toContain('Overdue');
    expect(el.querySelector('.invoice-head')!.textContent).toContain('Due 16 Feb 2026');
    expect(el.querySelector('.invoice-head')!.textContent).toMatch(/issued 2 Feb/);
    expect(el.textContent).toContain('€400.00 of €1,000.00 paid, €600.00 open.');
    expect(el.querySelector<HTMLInputElement>('#p-amount')!.value).toBe('600');
  });

  it('adds a payment in cents and says so', async () => {
    const paid: Invoice = { ...INVOICE, state: 'OVERDUE', paidCents: 59999, openCents: 40001 };
    const { el, sent, settle, type, submit } = await open([{ method: 'POST', path: /\/invoices\/71\/payments$/, body: paid }]);
    type('p-amount', '199.99');
    type('p-day', '2026-02-20');
    type('p-note', ' Second part ');
    submit();
    await settle();
    expect(sent).toEqual([{ method: 'POST', url: '/api/orgs/3/invoices/71/payments',
      body: { amountCents: 19999, paidOn: '2026-02-20', note: 'Second part' } }]);
    expect(el.textContent).toContain('Payment added.');
    expect(el.querySelector<HTMLInputElement>('#p-amount')!.value).toBe('400.01');
  });

  it('does not send more than what is open', async () => {
    const { el, sent, settle, type, submit } = await open();
    type('p-amount', '600.01');
    submit();
    await settle();
    expect(sent).toEqual([]);
    expect(el.querySelector('#p-problem')!.textContent).toContain('more than what is still open');
    expect(el.querySelector('#p-amount')!.getAttribute('aria-describedby')).toBe('p-problem');
  });

  it('asks before it removes a payment', async () => {
    const without: Invoice = { ...INVOICE, paidCents: 0, openCents: 100000, payments: [] };
    const { el, sent, settle } = await open([{ method: 'DELETE', path: /\/invoices\/71\/payments\/81$/, body: without }]);
    const button = el.querySelector<HTMLButtonElement>('[aria-label^="Remove the payment of €400.00"]')!;
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false);
    button.click();
    await settle();
    expect(sent).toEqual([]);
    ask.mockReturnValue(true);
    button.click();
    await settle();
    expect(sent.map((s) => s.url)).toEqual(['/api/orgs/3/invoices/71/payments/81']);
    expect(el.textContent).toContain('Payment removed.');
  });

  it('says what is to be paid back on a cancelled invoice, and takes no more', async () => {
    const { el } = await open([answers({ ...INVOICE, state: 'CANCELLED', openCents: 0, toPayBackCents: 40000, creditedById: 72, creditedByNumber: 13 })]);
    expect(el.textContent).toContain('€400.00 was paid on this invoice and has to be paid back.');
    expect(el.querySelector('#p-amount')).toBeNull();
    expect(el.querySelector('[aria-label^="Remove the payment"]')).not.toBeNull();
  });

  it('says it on the credit note as well, which has no payments of its own', async () => {
    const { el } = await open([answers({ ...INVOICE, kind: 'CREDIT_NOTE', state: undefined, dueOn: undefined, paidCents: 0, openCents: 0,
      toPayBackCents: 40000, payments: [], creditsInvoiceId: 70, creditsInvoiceNumber: 11 })]);
    expect(el.textContent).toContain('€400.00 was paid on the cancelled invoice and has to be paid back.');
    expect(el.querySelector('#payments-title')).toBeNull();
  });

  it('shows the terms on a draft and only sends a due date that was changed', async () => {
    const draft: Invoice = { ...INVOICE, status: 'DRAFT', state: undefined, number: undefined, issuedAt: undefined, issuedOn: undefined,
      dueOn: undefined, paymentTermsDays: 14, paidCents: 0, openCents: 0, payments: [] };
    const { el, sent, settle, type } = await open([answers(draft), { method: 'PATCH', path: /\/invoices\/71$/, body: draft }]);
    expect(el.textContent).toContain('Due 14 days after it is issued');
    expect(el.querySelector('#payments-title')).toBeNull();
    const save = () => el.querySelector('#d-due')!.closest('form')!.dispatchEvent(new Event('submit'));
    save();
    await settle();
    type('d-due', '2026-03-31');
    save();
    await settle();
    expect(sent.map((s) => s.body)).toEqual([{ taxRatePercent: 0, notes: '' }, { taxRatePercent: 0, notes: '', dueOn: '2026-03-31' }]);
  });
});

describe('the list of invoices', () => {
  afterEach(() => localStorage.clear());

  const rows = (el: HTMLElement) => [...el.querySelectorAll('tbody tr')].map((r) => r.querySelector('td')!.textContent!.trim());

  it('shows the state and what is open in total, and keeps the filter in the address', async () => {
    const { harness } = await renderPage('/invoices?state=overdue');
    const el = harness.fixture.nativeElement as HTMLElement;
    expect(rows(el)).toEqual(['Invoice 12']);
    expect(el.querySelector('.toolbar')!.textContent).toMatch(/€600.00\s*open, €600.00 of it overdue/);

    const select = el.querySelector<HTMLSelectElement>('.toolbar select')!;
    expect(select.value).toBe('OVERDUE');
    select.value = 'CANCELLED';
    select.dispatchEvent(new Event('change'));
    await harness.fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/invoices?state=cancelled');
    expect(rows(el)).toEqual(['Invoice 10']);
    expect(el.textContent).toContain('€50.00 to pay back');

    await harness.navigateByUrl('/invoices');
    await harness.fixture.whenStable();
    expect(rows(el)).toEqual(['Invoice 12', 'Invoice 11', 'Invoice 10', 'Draft invoice']);
  });
});

const WITH_EXPENSE: Invoice = {
  id: 9, kind: 'INVOICE', status: 'DRAFT', clientId: 5, clientName: 'Acme', periodFrom: '2025-03-01', periodTo: '2025-03-31', currency: 'EUR',
  groupBy: 'TASK', taxRatePercent: 0, subtotalCents: 27050, taxCents: 0, totalCents: 27050, createdAt: '2025-04-01T08:00:00Z',
  paidCents: 0, openCents: 0, toPayBackCents: 0, payments: [],
  lines: [
    { id: 1, position: 0, kind: 'TIME', projectName: 'WEB · Website', description: 'Design', minutes: 90, rateCents: 10000, amountCents: 15000 },
    { id: 2, position: 1, kind: 'EXPENSE', projectName: 'WEB · Website', description: 'Stock photos', date: '2025-03-03', amountCents: 12050 },
  ],
};

describe('the expenses on an invoice', () => {
  afterEach(() => localStorage.clear());

  for (const status of ['DRAFT', 'ISSUED'] as const) {
    it(`shows an expense with its day and amount and no hours or rate (${status})`, async () => {
      const { harness } = await renderPage('/invoices/9', true, [], [{ path: /^\/orgs\/3\/invoices\/9$/, body: { ...WITH_EXPENSE, status } }]);
      const el = harness.fixture.nativeElement as HTMLElement;
      const cells = [...el.querySelectorAll('.invoice-lines tbody tr')].map((row) =>
        [...row.querySelectorAll('td')].slice(1, 5).map((c) => c.textContent!.replace(/\s+/g, ' ').trim()));
      expect(cells[0]).toEqual(['Design', '1.50', '€100.00', '€150.00']);
      expect(cells[1]).toEqual(['Stock photos (expense, 3 Mar 2025)', '', '', '€120.50']);
      await expectNoAxeViolations(el);
    }, 20_000);
  }
});
