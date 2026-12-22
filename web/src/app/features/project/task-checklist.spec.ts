import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Announcer } from '../../core/announcer';
import { ChecklistItem, Task } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { ProjectStore } from './project.store';
import { TaskChecklist } from './task-checklist';

const item = (id: number, text: string, extra: Partial<ChecklistItem> = {}): ChecklistItem => ({ id, taskId: 2, text, done: false, ...extra });
const invoice = item(1, 'Send the invoice', { done: true, doneById: 4, doneByName: 'Ann', doneAt: '2026-03-02T09:00:00Z' });
const client = item(2, 'Tell the client');
const folder = item(3, 'Archive the folder');

const later = () => new Promise((resolve) => setTimeout(resolve, 5));

describe('TaskChecklist', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<TaskChecklist>;
  let store: ProjectStore;
  let el: HTMLElement;

  async function render(isTeam = true, items: ChecklistItem[] = [invoice, client, folder]) {
    TestBed.configureTestingModule({
      imports: [TaskChecklist],
      providers: [
        provideHttpClient(), provideHttpClientTesting(), ProjectStore,
        { provide: OrgContext, useValue: { isTeam: () => isTeam } },
      ],
    });
    http = TestBed.inject(HttpTestingController);
    store = TestBed.inject(ProjectStore);
    store.tasks.set([{ id: 2, title: 'Wrap up', status: 'TODO' }, { id: 5, title: 'Next', status: 'TODO' }] as Task[]);
    fixture = TestBed.createComponent(TaskChecklist);
    el = fixture.nativeElement as HTMLElement;
    document.body.append(el);
    fixture.componentRef.setInput('taskId', 2);
    await fixture.whenStable();
    http.expectOne('/api/tasks/2/checklist').flush(items);
    await fixture.whenStable();
  }

  afterEach(() => {
    http.verify();
    el.remove();
  });

  const settle = async () => {
    await fixture.whenStable();
    await later();
    await fixture.whenStable();
  };
  const texts = () => [...el.querySelectorAll('.checklist label')].map((l) => l.textContent?.trim());
  const box = (id: number) => el.querySelector<HTMLInputElement>(`#check-${id}`)!;
  const button = (name: string) => el.querySelector<HTMLButtonElement>(`[data-button="${name}"]`)!;
  const alert = () => el.querySelector('[role="alert"]')?.textContent;
  const field = () => el.querySelector<HTMLInputElement>('[aria-label="New checklist item"]')!;
  const counts = (id = 2) => [store.byId().get(id)?.checklistDone, store.byId().get(id)?.checklistTotal];
  const enter = () => el.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
  const paste = (text: string) => {
    const event = new Event('paste', { cancelable: true, bubbles: true });
    Object.defineProperty(event, 'clipboardData', { value: { getData: () => text } });
    field().dispatchEvent(event);
    return event;
  };

  it('shows the items, who ticked them and how many are open, and tells the board', async () => {
    await render();
    expect(texts()).toEqual(['Send the invoice', 'Tell the client', 'Archive the folder']);
    expect(box(1).checked).toBe(true);
    expect(el.querySelector('[data-item="1"]')?.textContent).toContain('Ann');
    expect(el.querySelector('h3')?.textContent).toContain('1/3 done, 2 open');
    expect(counts()).toEqual([1, 3]);
    expect(el.textContent).not.toContain('still open');
    store.tasks.update((all) => all.map((t) => ({ ...t, status: 'DONE' as const })));
    await fixture.whenStable();
    expect(el.textContent).toContain('This task is done with 2 items still open.');
  });

  it('ticks at once, with a request about the one item', async () => {
    await render();
    box(2).click();
    await fixture.whenStable();
    expect(counts()).toEqual([2, 3]);
    const patch = http.expectOne('/api/checklist-items/2');
    expect(patch.request.method).toBe('PATCH');
    expect(patch.request.body).toEqual({ done: true });
    patch.flush({ ...client, done: true, doneById: 5, doneByName: 'Bo', doneAt: '2026-03-02T09:00:00Z' });
    await fixture.whenStable();
    expect(el.querySelector('[data-item="2"]')?.textContent).toContain('Bo');
    expect(counts()).toEqual([2, 3]);
  });

  it('takes a tick back and says why when it is refused', async () => {
    await render();
    box(2).click();
    await fixture.whenStable();
    http.expectOne('/api/checklist-items/2').error(new ProgressEvent('error'));
    await fixture.whenStable();
    expect(box(2).checked).toBe(false);
    expect(counts()).toEqual([1, 3]);
    expect(alert()).toContain('"Tell the client" was not ticked: Cannot reach the server');
  });

  it('sends a tick and its undo in order, and ends on what the api said last', async () => {
    await render();
    box(2).click();
    await fixture.whenStable();
    box(2).click();
    await fixture.whenStable();
    // The second waits for the first, whose answer does not put the tick back meanwhile.
    http.expectOne('/api/checklist-items/2').flush({ ...client, done: true });
    await fixture.whenStable();
    expect(box(2).checked).toBe(false);
    const second = http.expectOne('/api/checklist-items/2');
    expect(second.request.body).toEqual({ done: false });
    second.flush({ code: 'internal_error', message: 'Broken' }, { status: 500, statusText: 'Error' });
    await fixture.whenStable();
    expect(box(2).checked).toBe(true);
    expect(alert()).toContain('was not opened again: Broken');
  });

  it('drops an item that somebody else removed', async () => {
    await render();
    box(2).click();
    http.expectOne('/api/checklist-items/2').flush({ code: 'not_found', message: 'x' }, { status: 404, statusText: 'Not Found' });
    await fixture.whenStable();
    expect(texts()).toEqual(['Send the invoice', 'Archive the folder']);
    expect(alert()).toContain('no longer on the list');
    expect(counts()).toEqual([1, 2]);
  });

  it('adds with Enter, keeps the focus, and gives the text back when it is refused', async () => {
    await render();
    field().focus();
    field().value = '  Order lunch ';
    enter();
    const post = http.expectOne('/api/tasks/2/checklist');
    expect(post.request.body).toEqual({ items: [{ text: 'Order lunch' }] });
    post.flush([item(9, 'Order lunch')]);
    await settle();
    expect(texts().at(-1)).toBe('Order lunch');
    expect(field().value).toBe('');
    expect(document.activeElement).toBe(field());
    expect(counts()).toEqual([1, 4]);

    enter();
    http.expectNone('/api/tasks/2/checklist');
    field().value = 'Pay';
    enter();
    http.expectOne('/api/tasks/2/checklist').flush({ code: 'checklist_full', message: 'This one is full.' }, { status: 409, statusText: 'Conflict' });
    await settle();
    expect(alert()).toContain('"Pay" was not added: This one is full.');
    expect(field().value).toBe('Pay');
  });

  it('makes several items of a pasted list, and leaves a single line to the field', async () => {
    await render();
    expect(paste('just this').defaultPrevented).toBe(false);
    http.expectNone('/api/tasks/2/checklist');
    expect(paste('- [ ] Backup\n2. Switch\n\n* Tell everybody\n').defaultPrevented).toBe(true);
    const post = http.expectOne('/api/tasks/2/checklist');
    expect(post.request.body).toEqual({ items: [{ text: 'Backup' }, { text: 'Switch' }, { text: 'Tell everybody' }] });
    post.flush([item(9, 'Backup'), item(10, 'Switch'), item(11, 'Tell everybody')]);
    await settle();
    expect(texts().slice(3)).toEqual(['Backup', 'Switch', 'Tell everybody']);
  });

  it('refuses a list that does not fit without asking', async () => {
    await render();
    paste(Array.from({ length: 98 }, (_, i) => `Item ${i}`).join('\n'));
    http.expectNone('/api/tasks/2/checklist');
    await fixture.whenStable();
    expect(alert()).toContain('room for 97 more');
  });

  it('moves with the buttons, keeps the focus on them, and stops at the ends', async () => {
    await render();
    const announce = vi.spyOn(TestBed.inject(Announcer), 'announce');
    button('down-1').focus();
    button('down-1').click();
    await settle();
    expect(texts()).toEqual(['Tell the client', 'Send the invoice', 'Archive the folder']);
    expect(document.activeElement).toBe(button('down-1'));
    expect(announce).toHaveBeenLastCalledWith('Send the invoice moved to place 2 of 3.');
    button('down-1').click();
    await settle();
    const first = http.expectOne('/api/checklist-items/1/move');
    expect(first.request.body).toEqual({ position: 1 });
    first.flush([client, invoice, folder]);
    // The answer to the first press does not undo the second.
    await settle();
    expect(texts()).toEqual(['Tell the client', 'Archive the folder', 'Send the invoice']);
    const second = http.expectOne('/api/checklist-items/1/move');
    expect(second.request.body).toEqual({ position: 2 });
    // Somebody added one in the meantime.
    second.flush([client, folder, invoice, item(8, 'New')]);
    await settle();
    expect(texts()).toEqual(['Tell the client', 'Archive the folder', 'Send the invoice', 'New']);
    expect(document.activeElement).toBe(button('down-1'));

    expect(button('up-2').getAttribute('aria-disabled')).toBe('true');
    button('up-2').click();
    http.expectNone('/api/checklist-items/2/move');
    expect(announce).toHaveBeenLastCalledWith('Tell the client is already first.');
  });

  it('puts the order back when moves are refused', async () => {
    await render();
    button('down-1').click();
    await settle();
    button('down-1').click();
    await settle();
    http.expectOne('/api/checklist-items/1/move').error(new ProgressEvent('error'));
    http.expectOne('/api/checklist-items/1/move').error(new ProgressEvent('error'));
    await settle();
    expect(texts()).toEqual(['Send the invoice', 'Tell the client', 'Archive the folder']);
    expect(alert()).toContain('"Send the invoice" was not moved');
  });

  it('moves by dragging, to where the pointer is among the other rows', async () => {
    await render();
    const rows = [...el.querySelectorAll<HTMLElement>('.checklist li')];
    rows.forEach((row, i) => (row.getBoundingClientRect = () => ({ top: i * 20, height: 20 }) as DOMRect));
    rows[0].querySelector('.drag-handle')!.dispatchEvent(new Event('dragstart', { bubbles: true }));
    const drop = new Event('drop', { cancelable: true });
    Object.defineProperty(drop, 'clientY', { value: 35 });
    el.querySelector('.checklist')!.dispatchEvent(drop);
    await fixture.whenStable();
    expect(texts()).toEqual(['Tell the client', 'Send the invoice', 'Archive the folder']);
    http.expectOne('/api/checklist-items/1/move').flush([client, invoice, folder]);
    // Something dropped that is not an item of this list does nothing.
    el.querySelector('.checklist')!.dispatchEvent(drop);
  });

  it('changes a text with Enter, keeps the field open when it is refused, and Escape gives up', async () => {
    await render();
    button('edit-2').click();
    await settle();
    const input = () => el.querySelector<HTMLInputElement>('[data-item="2"] input')!;
    expect(document.activeElement).toBe(input());
    input().value = 'Tell Ruth';
    input().dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    input().dispatchEvent(new Event('blur'));
    const patch = http.expectOne('/api/checklist-items/2');
    expect(patch.request.body).toEqual({ text: 'Tell Ruth' });
    patch.error(new ProgressEvent('error'));
    await settle();
    expect(input().value).toBe('Tell Ruth');
    expect(alert()).toContain('was not changed');

    input().dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    http.expectOne('/api/checklist-items/2').flush({ ...client, text: 'Tell Ruth' });
    await settle();
    expect(texts()).toEqual(['Send the invoice', 'Tell Ruth', 'Archive the folder']);
    expect(document.activeElement).toBe(button('edit-2'));

    button('edit-2').click();
    await settle();
    input().value = 'Never mind';
    const escape = new KeyboardEvent('keydown', { key: 'Escape', cancelable: true, bubbles: true });
    input().dispatchEvent(escape);
    await settle();
    expect(escape.defaultPrevented).toBe(true);
    expect(texts()[1]).toBe('Tell Ruth');
  });

  it('removes, moves the focus on, and does not mind that it was gone already', async () => {
    await render();
    button('remove-2').click();
    await settle();
    expect(texts()).toEqual(['Send the invoice', 'Archive the folder']);
    expect(document.activeElement).toBe(button('remove-3'));
    http.expectOne('/api/checklist-items/2').flush(null, { status: 404, statusText: 'Not Found' });
    await settle();
    expect(alert()).toBeUndefined();
    button('remove-3').click();
    http.expectOne('/api/checklist-items/3').error(new ProgressEvent('error'));
    await settle();
    expect(texts()).toEqual(['Send the invoice', 'Archive the folder']);
    expect(alert()).toContain('was not removed');
  });

  it('keeps the counts right for a task that was left while its answer was on the way', async () => {
    await render();
    const spoken = vi.spyOn(TestBed.inject(Announcer), 'alert');
    box(2).click();
    expect(counts()).toEqual([2, 3]);
    fixture.componentRef.setInput('taskId', 5);
    await fixture.whenStable();
    http.expectOne('/api/checklist-items/2').error(new ProgressEvent('error'));
    http.expectOne('/api/tasks/5/checklist').flush([item(20, 'Other')]);
    await fixture.whenStable();
    expect(counts()).toEqual([1, 3]);
    expect(counts(5)).toEqual([0, 1]);
    expect(texts()).toEqual(['Other']);
    expect(alert()).toBeUndefined();
    expect(spoken).toHaveBeenCalledWith(expect.stringContaining('"Tell the client" was not ticked'));
  });

  it('says that the list could not be read, and leaves the counts alone', async () => {
    await render();
    fixture.componentRef.setInput('taskId', 5);
    store.setChecklistCounts(5, 1, 4);
    await fixture.whenStable();
    http.expectOne('/api/tasks/5/checklist').error(new ProgressEvent('error'));
    await fixture.whenStable();
    expect(alert()).toContain('The checklist could not be read');
    expect(field()).toBeNull();
    expect(counts(5)).toEqual([1, 4]);
  });

  it('shows a client viewer the items and nothing to change them with', async () => {
    await render(false);
    expect(texts()).toHaveLength(3);
    expect(box(2).disabled).toBe(true);
    expect(el.querySelectorAll('button, form, .drag-handle')).toHaveLength(0);
  });

  it('shows a client viewer nothing where there is no checklist', async () => {
    await render(false, []);
    expect(el.querySelector('section')).toBeNull();
  });
});
