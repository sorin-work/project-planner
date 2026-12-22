import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth.service';
import { Label } from '../../core/models';
import { LabelsCard, deleteQuestion } from './labels.card';

const bug: Label = { id: 1, name: 'Bug', color: 'RED', taskCount: 1 };
const copy: Label = { id: 2, name: 'Copy', color: 'BLUE', taskCount: 0 };

describe('deleteQuestion', () => {
  it('says on how many tasks the label is', () => {
    expect(deleteQuestion(copy)).toBe('Delete the label "Copy"? It is on no task.');
    expect(deleteQuestion(bug)).toBe('Delete the label "Bug"? It is on 1 task and comes off it.');
    expect(deleteQuestion({ ...bug, taskCount: 12 })).toBe('Delete the label "Bug"? It is on 12 tasks and comes off all of them.');
  });
});

describe('LabelsCard', () => {
  let http: HttpTestingController;

  async function render() {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(AuthService).me.set({
      user: { id: 5, email: 'maya@example.com', name: 'Maya Collins', handle: 'maya' },
      organisations: [{ organisationId: 7, organisationName: 'Brightline Studio', role: 'MANAGER', currency: 'EUR' }],
    });
    http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(LabelsCard);
    fixture.detectChanges();
    http.expectOne('/api/orgs/7/labels').flush([bug, copy]);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    return { fixture, el, card: fixture.componentInstance as unknown as Record<string, unknown> & { add(): void; save(l: Label): void },
      names: () => [...el.querySelectorAll('.label-chip')].map((c) => c.textContent) };
  }

  afterEach(() => {
    http.verify();
    vi.restoreAllMocks();
  });

  it('adds a label in its place and says why one was refused', async () => {
    const { fixture, el, card, names } = await render();
    card['name'] = ' Brief ';
    card['color'] = 'GREEN';
    card.add();
    const add = http.expectOne('/api/orgs/7/labels');
    expect(add.request.body).toEqual({ name: 'Brief', color: 'GREEN' });
    add.flush({ id: 3, name: 'Brief', color: 'GREEN', taskCount: 0 });
    await fixture.whenStable();
    expect(names()).toEqual(['Brief', 'Bug', 'Copy']);

    card['name'] = 'bug';
    card.add();
    http.expectOne('/api/orgs/7/labels').flush(
      { status: 409, code: 'label_taken', message: 'There is already a label called bug' }, { status: 409, statusText: 'Conflict' });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('There is already a label called bug');
  });

  it('changes the name and the colour of a label', async () => {
    const { fixture, el, card, names } = await render();
    el.querySelector<HTMLButtonElement>('button[aria-label="Edit Bug"]')!.click();
    await fixture.whenStable();
    expect(el.querySelector<HTMLInputElement>('input[aria-label="Name of Bug"]')!.value).toBe('Bug');
    card['editName'] = 'Defect';
    card['editColor'] = 'PINK';
    card.save(bug);
    const put = http.expectOne('/api/orgs/7/labels/1');
    expect(put.request.method).toBe('PUT');
    expect(put.request.body).toEqual({ name: 'Defect', color: 'PINK' });
    put.flush({ ...bug, name: 'Defect', color: 'PINK' });
    await fixture.whenStable();
    expect(names()).toEqual(['Copy', 'Defect']);
    expect(el.querySelector('.label-edit')).toBeNull();
  });

  it('asks with the number of tasks as it is now, and deletes only after a yes', async () => {
    const { fixture, el, names } = await render();
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    const press = () => el.querySelector<HTMLButtonElement>('button[aria-label="Delete Bug"]')!.click();
    press();
    http.expectOne('/api/orgs/7/labels').flush([{ ...bug, taskCount: 4 }, copy]);
    expect(confirm).toHaveBeenCalledWith('Delete the label "Bug"? It is on 4 tasks and comes off all of them.');

    confirm.mockReturnValue(true);
    press();
    http.expectOne('/api/orgs/7/labels').flush([{ ...bug, taskCount: 4 }, copy]);
    const del = http.expectOne('/api/orgs/7/labels/1');
    expect(del.request.method).toBe('DELETE');
    del.flush(null);
    await fixture.whenStable();
    expect(names()).toEqual(['Copy']);
  });
});
