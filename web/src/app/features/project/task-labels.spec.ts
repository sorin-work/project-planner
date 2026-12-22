import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Project, Task, TaskLabel } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { ProjectStore } from './project.store';
import { TaskLabels } from './task-labels';

const bug: TaskLabel = { id: 3, name: 'Bug', color: 'RED' };
const copy: TaskLabel = { id: 7, name: 'Copy', color: 'BLUE' };
const mobile: TaskLabel = { id: 9, name: 'Mobile', color: 'TEAL' };

function task(id: number, labels?: TaskLabel[]): Task {
  return {
    id, projectId: 1, title: `Task ${id}`, status: 'TODO', priority: 'MEDIUM', milestone: false, position: 0,
    createdAt: '2026-02-20T09:00:00Z', updatedAt: '2026-02-20T09:00:00Z', predecessors: [], subtaskCount: 0, loggedHours: 0, labels,
  };
}

describe('TaskLabels', () => {
  let http: HttpTestingController;

  async function render(isTeam: boolean) {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), ProjectStore, { provide: OrgContext, useValue: { isTeam: () => isTeam } }],
    });
    http = TestBed.inject(HttpTestingController);
    const store = TestBed.inject(ProjectStore);
    store.project.set({ id: 1, organisationId: 5 } as Project);
    store.tasks.set([task(1, [bug]), task(2)]);
    const fixture = TestBed.createComponent(TaskLabels);
    fixture.componentRef.setInput('taskId', 1);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    return { fixture, store, el, chips: () => [...el.querySelectorAll('.label-chips li')].map((c) => c.textContent?.trim()) };
  }

  async function open(rendered: Awaited<ReturnType<typeof render>>) {
    const details = rendered.el.querySelector('details')!;
    details.open = true;
    // The toggle event comes a moment later.
    await new Promise((resolve) => setTimeout(resolve));
    http.match('/api/orgs/5/labels').forEach((r) => r.flush([bug, copy, mobile].map((l) => ({ ...l, taskCount: 1 }))));
    await rendered.fixture.whenStable();
    return (name: string) => [...rendered.el.querySelectorAll('fieldset label')].find((l) => l.textContent?.includes(name))!.querySelector('input')!;
  }

  /** The schedule is read again after every change of a task. */
  const schedule = () => http.match((r) => r.url.startsWith('/api/projects/1/'));

  it('shows a client viewer the chips and nothing to change', async () => {
    const { fixture, el, chips } = await render(false);
    expect(chips()).toEqual(['Bug']);
    expect(el.querySelector('details')).toBeNull();
    fixture.componentRef.setInput('taskId', 2);
    await fixture.whenStable();
    expect(el.textContent).toContain('None');
  });

  it('asks for the labels only when the list is opened', async () => {
    const rendered = await render(true);
    http.expectNone('/api/orgs/5/labels');
    const box = await open(rendered);
    expect([box('Bug').checked, box('Copy').checked]).toEqual([true, false]);
  });

  it('sends quick changes one after the other, the last one with all of them', async () => {
    const rendered = await render(true);
    const box = await open(rendered);
    box('Copy').click();
    await rendered.fixture.whenStable();
    // Shown at once, before it is saved.
    expect(rendered.chips()).toEqual(['Bug', 'Copy']);
    box('Mobile').click();
    await rendered.fixture.whenStable();
    box('Bug').click();
    await rendered.fixture.whenStable();

    const first = http.expectOne('/api/tasks/1');
    expect(first.request.body).toEqual({ labelIds: [3, 7] });
    first.flush({ task: task(1, [bug, copy]), rescheduled: [] });
    const last = http.expectOne('/api/tasks/1');
    expect(last.request.body).toEqual({ labelIds: [7, 9] });
    last.flush({ task: task(1, [copy, mobile]), rescheduled: [] });
    await rendered.fixture.whenStable();
    http.expectNone('/api/tasks/1');
    expect(rendered.chips()).toEqual(['Copy', 'Mobile']);
    schedule();
  });

  it('keeps a change that waits when another task is opened', async () => {
    const rendered = await render(true);
    const box = await open(rendered);
    box('Copy').click();
    await rendered.fixture.whenStable();
    box('Mobile').click();
    rendered.fixture.componentRef.setInput('taskId', 2);
    await rendered.fixture.whenStable();
    expect(rendered.chips()).toEqual([]);
    http.expectOne('/api/tasks/1').flush({ task: task(1, [bug, copy]), rescheduled: [] });
    expect(http.expectOne('/api/tasks/1').request.body).toEqual({ labelIds: [3, 7, 9] });
    schedule();
  });

  it('goes back to what is saved when a change is refused, says why and reads the labels again', async () => {
    const rendered = await render(true);
    const box = await open(rendered);
    box('Copy').click();
    await rendered.fixture.whenStable();
    http.expectOne('/api/tasks/1').flush(
      { status: 400, code: 'unknown_label', message: 'One of these labels does not exist any more' }, { status: 400, statusText: 'Bad Request' });
    http.expectOne('/api/projects/1/tasks').flush([task(1), task(2)]);
    http.expectOne('/api/orgs/5/labels').flush([{ ...copy, taskCount: 0 }]);
    await rendered.fixture.whenStable();
    expect(rendered.el.querySelector('[role="alert"]')?.textContent).toContain('does not exist any more');
    expect(rendered.chips()).toEqual([]);
    expect(rendered.el.querySelectorAll('fieldset input')).toHaveLength(1);
  });
});
