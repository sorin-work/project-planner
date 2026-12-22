import { expectNoAxeViolations } from '../../../testing/axe';
import { renderPage } from '../../../testing/render-page';
import { Invoice } from '../../core/models';

const INVOICE: Invoice = {
  id: 9, kind: 'INVOICE', status: 'DRAFT', clientId: 5, clientName: 'Acme', periodFrom: '2025-03-01', periodTo: '2025-03-31', currency: 'EUR',
  groupBy: 'TASK', taxRatePercent: 0, subtotalCents: 27050, taxCents: 0, totalCents: 27050, createdAt: '2025-04-01T08:00:00Z',
  lines: [
    { id: 1, position: 0, kind: 'TIME', projectName: 'WEB · Website', description: 'Design', minutes: 90, rateCents: 10000, amountCents: 15000 },
    { id: 2, position: 1, kind: 'EXPENSE', projectName: 'WEB · Website', description: 'Stock photos', date: '2025-03-03', amountCents: 12050 },
  ],
};

describe('InvoicePage', () => {
  afterEach(() => localStorage.clear());

  for (const status of ['DRAFT', 'ISSUED'] as const) {
    it(`shows an expense with its day and amount and no hours or rate (${status})`, async () => {
      const { harness } = await renderPage('/invoices/9', true, [], [{ path: /^\/orgs\/3\/invoices\/9$/, body: { ...INVOICE, status } }]);
      const el = harness.fixture.nativeElement as HTMLElement;
      const cells = [...el.querySelectorAll('.invoice-lines tbody tr')].map((row) =>
        [...row.querySelectorAll('td')].slice(1, 5).map((c) => c.textContent!.replace(/\s+/g, ' ').trim()));
      expect(cells[0]).toEqual(['Design', '1.50', '€100.00', '€150.00']);
      expect(cells[1]).toEqual(['Stock photos (expense, 3 Mar 2025)', '', '', '€120.50']);
      await expectNoAxeViolations(el);
    }, 20_000);
  }
});
