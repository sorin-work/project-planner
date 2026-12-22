import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { AuthService } from '../../core/auth.service';
import { Project, Task } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { ListTab } from './list.tab';
import { ProjectStore } from './project.store';

function task(id: number, title: string, extra: Partial<Task> = {}): Task {
  return {
    id, projectId: 1, title, status: 'TODO', priority: 'MEDIUM', milestone: false, position: 0,
    createdAt: '2026-02-20T09:00:00Z', updatedAt: '2026-02-20T09:00:00Z', predecessors: [], subtaskCount: 0, loggedHours: 0,
    ...extra,
  };
}

describe('ListTab filters', () => {
  let harness: RouterTestingHarness;
  let team: boolean;
  let router: Router;

  const el = () => harness.routeNativeElement as HTMLElement;
  const titles = () => [...el().querySelectorAll('.task-title')].map((b) => b.textContent?.trim());

  beforeEach(async () => {
    team = true;
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([{ path: 'list', component: ListTab }]),
        ProjectStore,
        { provide: OrgContext, useValue: { isTeam: () => team } },
        { provide: AuthService, useValue: { user: () => ({ id: 7 }) } },
      ],
    });
    TestBed.inject(ProjectStore).tasks.set([
      task(1, 'Website', { assigneeId: 7, assigneeName: 'Tom' }),
      task(2, 'Contact form', { parentId: 1, status: 'DONE', assigneeId: 3, assigneeName: 'Lena' }),
      task(3, 'Print the form', { priority: 'HIGH' }),
      task(4, 'Newsletter', { status: 'DONE' }),
    ]);
    router = TestBed.inject(Router);
    harness = await RouterTestingHarness.create();
  });

  it('shows everything without a filter', async () => {
    await harness.navigateByUrl('/list');
    expect(titles()).toEqual(['Website', 'Contact form', 'Print the form', 'Newsletter']);
    expect(el().querySelector('[role="status"]')?.textContent?.trim()).toBe('4 tasks');
  });

  it('shows how much of a checklist is ticked, and follows it', async () => {
    const store = TestBed.inject(ProjectStore);
    await harness.navigateByUrl('/list');
    expect(el().querySelector('app-checklist-count')?.textContent?.trim()).toBe('');
    store.setChecklistCounts(1, 3, 5);
    await harness.fixture.whenStable();
    expect(el().querySelector('app-checklist-count')?.textContent).toContain('✓ 3/5');
    expect(el().querySelector('app-checklist-count .sr-only')?.textContent).toBe('3 of 5 checklist items done');
  });

  it('takes the filter from the address, as after a reload or the back button', async () => {
    await harness.navigateByUrl('/list?q=form&status=DONE');

    // The parent stays for its subtask, greyed out, and does not count.
    expect(titles()).toEqual(['Website', 'Contact form']);
    expect(el().querySelector('tr.context-row .task-title')?.textContent?.trim()).toBe('Website');
    expect(el().querySelector('[role="status"]')?.textContent?.trim()).toBe('1 of 4 tasks');
    expect((el().querySelector('input[type="search"]') as HTMLInputElement).value).toBe('form');
  });

  it('writes a change into the address without losing the open task or adding a step to the history', async () => {
    await harness.navigateByUrl('/list?task=3');
    const navigate = vi.spyOn(router, 'navigate');

    const text = el().querySelector('input[type="search"]') as HTMLInputElement;
    text.value = 'form';
    text.dispatchEvent(new Event('input'));
    await harness.fixture.whenStable();

    expect(navigate.mock.calls[0][1]).toMatchObject({ queryParamsHandling: 'merge', replaceUrl: true });
    expect(router.url).toBe('/list?task=3&q=form');
    expect(titles()).toEqual(['Website', 'Contact form', 'Print the form']);

    const priority = el().querySelector('select[aria-label="Filter by priority"]') as HTMLSelectElement;
    priority.value = 'HIGH';
    priority.dispatchEvent(new Event('change'));
    await harness.fixture.whenStable();
    expect(router.url).toBe('/list?task=3&q=form&priority=HIGH');
    expect(titles()).toEqual(['Print the form']);
  });

  it('filters by several labels, any of them, and keeps them in the address', async () => {
    const bug = { id: 3, name: 'Bug', color: 'RED' as const };
    const copy = { id: 9, name: 'Copy', color: 'BLUE' as const };
    TestBed.inject(ProjectStore).tasks.set([
      task(1, 'Website', { labels: [bug, copy] }), task(2, 'Contact form', { labels: [copy] }), task(3, 'Newsletter'),
    ]);
    await harness.navigateByUrl('/list?labels=3');
    expect(titles()).toEqual(['Website']);
    expect([...el().querySelectorAll('.tasks-table .label-chip')].map((c) => c.textContent?.trim())).toEqual(['Bug', 'Copy']);
    expect(el().querySelector('app-label-picker summary')?.textContent?.trim()).toBe('Labels: 1');

    const boxes = () => [...el().querySelectorAll<HTMLInputElement>('app-label-picker input')];
    expect(boxes().map((b) => b.checked)).toEqual([true, false]);
    boxes()[1].click();
    await harness.fixture.whenStable();
    expect(router.url).toBe('/list?labels=3,9');
    expect(titles()).toEqual(['Website', 'Contact form']);

    boxes()[0].click();
    await harness.fixture.whenStable();
    boxes()[1].click();
    await harness.fixture.whenStable();
    expect(router.url).toBe('/list');
    expect(titles()).toHaveLength(3);
  });

  it('clears the filter and leaves the rest of the address alone', async () => {
    await harness.navigateByUrl('/list?task=3&q=zzz&mine=1');
    expect(titles()).toEqual([]);
    expect(el().textContent).toContain('No task matches the filter.');

    const clear = [...el().querySelectorAll('button')].find((b) => b.textContent?.trim() === 'Clear') as HTMLButtonElement;
    clear.click();
    await harness.fixture.whenStable();
    expect(router.url).toBe('/list?task=3');
    expect(titles()).toHaveLength(4);
  });

  for (const [who, isTeam] of [['the team', true], ['a client viewer', false]] as const) {
    it(`${isTeam ? 'offers' : 'does not offer'} the import to ${who}`, async () => {
      team = isTeam;
      await harness.navigateByUrl('/list');
      const buttons = [...el().querySelectorAll('button')].map((b) => b.textContent?.trim());
      expect(buttons.includes('Import')).toBe(isTeam);
    });
  }
});

describe('ListTab with several tasks ticked', () => {
  let harness: RouterTestingHarness;
  let http: HttpTestingController;
  let team: boolean;

  const el = () => harness.routeNativeElement as HTMLElement;
  const box = (title: string) => el().querySelector<HTMLInputElement>(`input[aria-label="Select ${title}"]`);
  const all = () => el().querySelector<HTMLInputElement>('.bulk-bar input[type="checkbox"]')!;
  const count = () => el().querySelector('.bulk-bar [role="status"]')!.textContent!.trim();
  const button = (text: string) => [...el().querySelectorAll<HTMLButtonElement>('.bulk-bar button')].find((b) => b.textContent?.trim() === text)!;
  const ticked = () => [...el().querySelectorAll<HTMLInputElement>('.task-pick:checked')].map((b) => b.getAttribute('aria-label'));

  async function click(target: HTMLElement, shiftKey = false): Promise<void> {
    target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, shiftKey }));
    await harness.fixture.whenStable();
  }

  async function choose(label: string, value: string): Promise<void> {
    const control = el().querySelector<HTMLInputElement | HTMLSelectElement>(`.bulk-bar [aria-label="${label}"]`)!;
    control.value = value;
    control.dispatchEvent(new Event(control instanceof HTMLSelectElement ? 'change' : 'input'));
    await harness.fixture.whenStable();
  }

  async function open(url = '/list'): Promise<void> {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([{ path: 'list', component: ListTab }]),
        ProjectStore,
        { provide: OrgContext, useValue: { isTeam: () => team } },
        { provide: AuthService, useValue: { user: () => ({ id: 7 }) } },
      ],
    });
    const store = TestBed.inject(ProjectStore);
    store.project.set({ id: 1, organisationId: 3, name: 'Site' } as Project);
    store.tasks.set([
      task(1, 'Website', { subtaskCount: 2 }),
      task(2, 'Contact form', { parentId: 1 }),
      task(3, 'Imprint', { parentId: 1, status: 'DONE' }),
      task(4, 'Print the form'),
      task(5, 'Newsletter'),
    ]);
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(url);
  }

  beforeEach(() => (team = true));

  afterEach(() => vi.restoreAllMocks());

  it('shows no boxes and no bar to a client viewer', async () => {
    team = false;
    await open();
    expect(el().querySelectorAll('.task-title')).toHaveLength(5);
    expect(el().querySelector('.task-pick')).toBeNull();
    expect(el().querySelector('app-bulk-bar')).toBeNull();
  });

  it('ticks one, a range with Shift, and all that are shown', async () => {
    await open();
    expect(button('Delete')).toBeUndefined();
    await click(box('Contact form')!);
    expect(count()).toBe('1 selected');
    expect(all().indeterminate).toBe(true);
    await click(box('Print the form')!, true);
    expect(ticked()).toEqual(['Select Contact form', 'Select Imprint', 'Select Print the form']);
    await click(all());
    expect(count()).toBe('5 selected');
    expect(all().checked).toBe(true);
    await click(all());
    expect(count()).toBe('');
    expect(ticked()).toEqual([]);
  });

  it('drops what a filter hides, for good', async () => {
    await open();
    await click(all());
    await harness.navigateByUrl('/list?q=form');
    // The parent is only there for its subtask, and has no box.
    expect(box('Website')).toBeNull();
    expect(count()).toBe('2 selected');
    await harness.navigateByUrl('/list');
    expect(ticked()).toEqual(['Select Contact form', 'Select Print the form']);
  });

  it('moves the ticked ones, says what happened and keeps them ticked', async () => {
    await open();
    await click(box('Print the form')!);
    await click(box('Newsletter')!);
    await choose('What to change', 'shift');
    await click(button('Apply'));
    expect(el().querySelector('[role="alert"]')?.textContent).toContain('Type a whole number');
    await choose('Working days, negative for earlier', '-3');
    await click(button('Apply'));
    const call = http.expectOne('/api/projects/1/tasks/bulk');
    expect(call.request.body).toEqual({ taskIds: [4, 5], shiftDays: -3 });
    // A second click while the first is on its way sends nothing.
    await click(button('Apply'));
    call.flush({ changed: [task(4, 'Print the form', { startDate: '2026-03-02', dueDate: '2026-03-03' })], rescheduled: [], deleted: [],
      withoutDates: [{ id: 5, title: 'Newsletter' }] });
    await harness.fixture.whenStable();

    expect(el().querySelector('[role="alert"]')).toBeNull();
    expect(el().querySelector('.alert.info')?.textContent).toContain('Moved 1 task. Left out, without dates: Newsletter.');
    expect(el().textContent).toContain('2 Mar');
    expect(count()).toBe('2 selected');
    http.expectNone('/api/projects/1/tasks');
  });

  it('reads the places on the board again after a status, and the list after a refusal', async () => {
    await open();
    await click(box('Newsletter')!);
    await choose('Set status', 'DONE');
    await click(button('Apply'));
    http.expectOne('/api/projects/1/tasks/bulk').flush({ changed: [task(5, 'Newsletter', { status: 'DONE' })], rescheduled: [], deleted: [], withoutDates: [] });
    http.expectOne('/api/projects/1/tasks').flush([task(4, 'Print the form'), task(5, 'Newsletter', { status: 'DONE' })]);
    await harness.fixture.whenStable();
    expect(count()).toBe('1 selected');

    await click(box('Print the form')!);
    await choose('What to change', 'priority');
    await choose('Set priority', 'HIGH');
    await click(button('Apply'));
    http.expectOne('/api/projects/1/tasks/bulk').flush({ status: 400, code: 'unknown_task', message: 'Some of these tasks are not in this project any more.' },
      { status: 400, statusText: 'Bad Request' });
    http.expectOne('/api/projects/1/tasks').flush([task(5, 'Newsletter', { status: 'DONE' })]);
    await harness.fixture.whenStable();
    expect(el().querySelector('[role="alert"]')?.textContent).toContain('not in this project any more');
    expect(count()).toBe('1 selected');
  });

  it('asks before it deletes, with the subtasks counted, and keeps the focus on the bar afterwards', async () => {
    await open();
    document.body.appendChild(el());
    await click(box('Website')!);
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false);
    await click(button('Delete'));
    expect(ask).toHaveBeenCalledWith("Delete 1 task and 2 subtasks? This can't be undone.");
    http.expectNone('/api/projects/1/tasks/bulk');

    ask.mockReturnValue(true);
    button('Delete').focus();
    await click(button('Delete'));
    const call = http.expectOne('/api/projects/1/tasks/bulk');
    expect(call.request.body).toEqual({ taskIds: [1], delete: true });
    call.flush({ changed: [], rescheduled: [], deleted: [1, 2, 3], withoutDates: [] });
    await harness.fixture.whenStable();
    await new Promise((resolve) => setTimeout(resolve));
    expect([...el().querySelectorAll('.task-title')].map((b) => b.textContent?.trim())).toEqual(['Print the form', 'Newsletter']);
    expect(count()).toBe('');
    expect(document.activeElement).toBe(el().querySelector('.bulk-bar'));
  });

  it('refuses more than the API takes', async () => {
    await open();
    TestBed.inject(ProjectStore).tasks.set(Array.from({ length: 201 }, (_, i) => task(i + 1, `T${i + 1}`)));
    await harness.fixture.whenStable();
    await click(all());
    expect(el().textContent).toContain('At most 200 tasks can be changed at once.');
    expect(button('Delete').disabled).toBe(true);
    await click(box('T201')!);
    expect(button('Delete').disabled).toBe(false);
  });
});
