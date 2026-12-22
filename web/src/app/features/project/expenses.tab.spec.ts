import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth.service';
import { Expense, Member, Project, Role } from '../../core/models';
import { ExpensesTab } from './expenses.tab';
import { ProjectStore } from './project.store';

const photos: Expense = {
  id: 71, projectId: 7, userId: 2, userName: 'Bo Kim', date: '2026-03-03', category: 'LICENCES', description: 'Stock photos',
  amountCents: 12050, billable: true, invoiced: false,
};
const train: Expense = {
  id: 70, projectId: 7, userId: 1, userName: 'Ann Lee', date: '2026-03-02', category: 'TRAVEL', description: 'Train', amountCents: 4900,
  billable: false, invoiced: true,
};

describe('ExpensesTab', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<ExpensesTab>;
  let el: HTMLElement;

  async function open(role: Role, expenses: Expense[] | null, status = 'ACTIVE'): Promise<void> {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), ProjectStore] });
    TestBed.inject(AuthService).me.set({
      user: { id: 1, email: 'ann@example.com', name: 'Ann Lee', handle: 'ann' },
      organisations: [{ organisationId: 3, organisationName: 'Brightline', role, currency: 'EUR' }],
    });
    http = TestBed.inject(HttpTestingController);
    const store = TestBed.inject(ProjectStore);
    store.project.set({ id: 7, organisationId: 3, clientId: 5, name: 'Site', code: 'SITE', status } as Project);
    store.members.set([
      { userId: 1, name: 'Ann Lee', role }, { userId: 2, name: 'Bo Kim', role: 'MEMBER' }, { userId: 3, name: 'Cy', role: 'CLIENT' },
    ] as Member[]);
    fixture = TestBed.createComponent(ExpensesTab);
    await fixture.whenStable();
    if (expenses) {
      http.expectOne('/api/projects/7/expenses').flush(expenses);
      await fixture.whenStable();
    }
    el = fixture.nativeElement as HTMLElement;
  }

  afterEach(() => http.verify());

  async function type(selector: string, value: string): Promise<void> {
    const input = el.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  async function submit(): Promise<void> {
    el.querySelector<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  const button = (label: string) => el.querySelector<HTMLButtonElement>(`button[aria-label="${label}"]`);

  it('shows a member their own, without a total, a person or a CSV, and adds one to the cent', async () => {
    await open('MEMBER', [{ ...train, invoiced: false }]);
    expect(el.textContent).toContain('Your expenses');
    expect(el.textContent).toContain('€49.00');
    expect(el.textContent).not.toContain('not billable.');
    expect(el.textContent).not.toContain('Spent by');
    expect(el.textContent).not.toContain('Download');

    await type('#ex-date', '2026-03-04');
    await type('#ex-description', ' Fonts ');
    await type('#ex-amount', '1,234');
    await submit();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('without a thousands separator');

    await type('#ex-amount', '4.35');
    await submit();
    const post = http.expectOne({ method: 'POST', url: '/api/projects/7/expenses' });
    // Client work, so billable by default. A member never says whose it is.
    expect(post.request.body).toEqual({ date: '2026-03-04', category: 'OTHER', description: 'Fonts', amountCents: 435, billable: true });
    post.flush({ ...train, id: 72, date: '2026-03-04', description: 'Fonts', amountCents: 435, billable: true, invoiced: false });
    await fixture.whenStable();
    const rows = [...el.querySelectorAll('tbody tr')].map((r) => r.textContent);
    expect(rows).toHaveLength(2);
    expect(rows[0]).toContain('Fonts');
    expect(el.querySelector('[role="alert"]')).toBeNull();
    expect(el.querySelector<HTMLInputElement>('#ex-amount')!.value).toBe('');
  });

  it('gives a manager everybody, the totals, and the choice of whose it is', async () => {
    await open('MANAGER', [photos, train]);
    expect(el.textContent).toContain('€120.50 billable, €49.00 not billable.');
    expect([...el.querySelectorAll('#ex-who option')].map((o) => o.textContent)).toEqual(['Ann Lee', 'Bo Kim']);
    // What is on an invoice has no buttons.
    expect(button('Change Train')).toBeNull();
    expect(button('Delete Train')).toBeNull();
    expect(el.textContent).toContain('On an invoice');

    button('Change Stock photos')!.click();
    await fixture.whenStable();
    expect(el.querySelector<HTMLInputElement>('#ex-amount')!.value).toBe('120.50');
    expect(el.textContent).toContain('Spent by Bo Kim.');
    await type('#ex-amount', '99');
    await submit();
    const put = http.expectOne({ method: 'PUT', url: '/api/projects/7/expenses/71' });
    expect(put.request.body).toEqual({ date: '2026-03-03', category: 'LICENCES', description: 'Stock photos', amountCents: 9900, billable: true });
    put.flush({ status: 409, code: 'invoiced', message: 'This expense is on an invoice' }, { status: 409, statusText: 'Conflict' });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('on an invoice');
    // What was typed is still there.
    expect(el.querySelector<HTMLInputElement>('#ex-amount')!.value).toBe('99');
  });

  it('deletes after asking', async () => {
    await open('OWNER', [photos]);
    const ask = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    button('Delete Stock photos')!.click();
    http.expectNone({ method: 'DELETE', url: '/api/projects/7/expenses/71' });
    button('Delete Stock photos')!.click();
    http.expectOne({ method: 'DELETE', url: '/api/projects/7/expenses/71' }).flush(null);
    await fixture.whenStable();
    expect(el.textContent).toContain('No expenses yet.');
    ask.mockRestore();
  });

  it('downloads a range, of this project or of all of them', async () => {
    await open('OWNER', []);
    const tab = fixture.componentInstance as unknown as { from: string; to: string; allProjects: boolean; csv(): void };
    tab.from = '2026-02-01';
    tab.to = '2026-02-28';
    tab.csv();
    const one = http.expectOne((r) => r.url === '/api/orgs/3/expenses.csv');
    expect(one.request.params.toString()).toBe('from=2026-02-01&to=2026-02-28&projectId=7');
    one.flush(new Blob(['no']), { status: 400, statusText: 'Bad request' });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('could not be downloaded');
    tab.allProjects = true;
    tab.csv();
    const all = http.expectOne((r) => r.url === '/api/orgs/3/expenses.csv');
    expect(all.request.params.has('projectId')).toBe(false);
    all.flush(new Blob(['no']), { status: 400, statusText: 'Bad request' });
  });

  it('takes nothing new on a finished project, and asks for nothing as a client viewer', async () => {
    await open('MEMBER', [{ ...train, invoiced: false }], 'DONE');
    expect(el.querySelector('form')).toBeNull();
    expect(button('Change Train')).toBeNull();
    expect(button('Delete Train')).not.toBeNull();
    http.verify();
    TestBed.resetTestingModule();
    await open('CLIENT', null);
    expect(el.textContent).toContain('Expenses are for the team.');
  });
});
