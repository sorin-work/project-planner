import { HttpErrorResponse } from '@angular/common/http';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Observable, Subject, of, throwError } from 'rxjs';
import { ImportResult, ImportedRow } from '../../core/models';
import { ImportBody } from '../../core/task.api';
import { expectNoAxeViolations } from '../../../testing/axe';
import { ImportDialog } from './import-dialog';
import { ProjectStore } from './project.store';

/** What the API would answer when nothing is wrong with the rows. */
function fine(body: ImportBody, extra: Partial<ImportResult> = {}): ImportResult {
  const rows = body.rows.map((row, i): ImportedRow => ({
    row: i + 1, title: row.title, phase: row.phase, parent: row.parent, assigneeName: row.assignee, status: row.status ?? 'TODO',
    priority: row.priority ?? 'MEDIUM', estimateHours: row.estimateHours, startDate: row.startDate, dueDate: row.dueDate,
    milestone: row.milestone ?? false, mistakes: [],
  }));
  return { imported: !body.dryRun, rows, newPhases: [], ...extra };
}

describe('ImportDialog', () => {
  let fixture: ComponentFixture<ImportDialog>;
  let sent: ImportBody[];
  let answer: (body: ImportBody) => Observable<ImportResult>;
  let imported: ImportResult[];
  let closed: number;

  const el = () => fixture.nativeElement as HTMLElement;
  const button = (name: string) => [...el().querySelectorAll('button')].find((b) => b.textContent?.trim() === name) as HTMLButtonElement;
  const press = async (name: string) => {
    button(name).click();
    await fixture.whenStable();
  };
  const heading = () => el().querySelector('h2')!.textContent;
  const alert = () => el().querySelector('[role="alert"]')?.textContent?.trim();
  const area = () => el().querySelector<HTMLTextAreaElement>('#import-text')!;
  const select = (id: string) => el().querySelector<HTMLSelectElement>(`#import-${id}`)!;
  const picked = (id: string) => select(id).selectedOptions[0]?.textContent?.trim();
  const choose = async (id: string, label: string) => {
    const box = select(id);
    box.selectedIndex = [...box.options].findIndex((o) => o.textContent?.trim().startsWith(label));
    box.dispatchEvent(new Event('change'));
    await fixture.whenStable();
  };
  const paste = async (text: string) => {
    area().value = text;
    area().dispatchEvent(new Event('input'));
    await press('Next');
  };

  beforeEach(async () => {
    sent = [];
    imported = [];
    closed = 0;
    answer = (body) => of(fine(body));
    TestBed.configureTestingModule({
      providers: [{
        provide: ProjectStore,
        useValue: {
          importRows: (body: ImportBody) => {
            sent.push(body);
            return answer(body);
          },
        },
      }],
    });
    fixture = TestBed.createComponent(ImportDialog);
    fixture.componentInstance.imported.subscribe((result) => imported.push(result));
    fixture.componentInstance.closed.subscribe(() => closed++);
    document.body.append(fixture.nativeElement);
    fixture.componentRef.setInput('open', true);
    await fixture.whenStable();
  });

  afterEach(() => el().remove());

  it('goes from pasted rows to imported tasks', async () => {
    expect(el().querySelector('dialog')!.hasAttribute('open')).toBe(true);
    expect(document.activeElement).toBe(el().querySelector('h2'));
    await expectNoAxeViolations(el());

    await paste('Title;Phase;Parent;Due;Estimate\nLogo;Brand;;25.03.2026;1,5\nSketch;;Logo;26.03.2026;');
    expect(heading()).toContain('which column is which');
    // The focus is on the heading of the new step: the button that was pressed is gone.
    expect(document.activeElement).toBe(el().querySelector('h2'));
    expect(picked('title')).toBe('Title (Logo)');
    expect(picked('due')).toBe('Due (25.03.2026)');
    expect(picked('description')).toBe('Not in the file');
    expect(picked('order')).toBe('the day first');
    expect(el().textContent).toContain('25.03.2026 is 25 Mar');
    await expectNoAxeViolations(el());

    answer = (body) => of(fine(body, { newPhases: ['Brand'] }));
    await press('Check');
    expect(sent[0]).toMatchObject({
      dryRun: true, leaveUnknownUnassigned: false,
      rows: [{ title: 'Logo', phase: 'Brand', dueDate: '2026-03-25', estimateHours: 1.5 }, { title: 'Sketch', parent: 'Logo', dueDate: '2026-03-26' }],
    });
    expect(el().querySelector('[role="status"]')?.textContent).toBe('2 tasks will be made, 1 of them a subtask, and a new phase: Brand.');
    expect(el().querySelectorAll('tbody tr')).toHaveLength(2);
    await expectNoAxeViolations(el());

    await press('Import 2 tasks');
    expect(sent[1]).toEqual({ ...sent[0], dryRun: false });
    expect(imported).toHaveLength(1);
    expect(closed).toBe(1);
    expect(el().querySelector('dialog')!.hasAttribute('open')).toBe(false);
    // Done with it: the next import starts empty.
    expect(heading()).toBe('Import tasks');
    expect(area().value).toBe('');
  }, 20_000);

  it('asks which number is the day when the dates do not say', async () => {
    await paste('Title,Start\nLogo,03/04/2026');
    expect(picked('order')).toBe('Please choose');
    expect(el().querySelector('#import-order-hint')?.textContent).toMatch(/03\/04\/2026 can be 3 Apr.* or 4 Mar/);

    await press('Check');
    expect(alert()).toBe('Say whether the day or the month comes first in the dates.');
    expect(sent).toEqual([]);

    await choose('order', 'the month first');
    await press('Check');
    expect(sent[0].rows[0].startDate).toBe('2026-03-04');
  });

  it('shows the mistakes at their rows, its own and those of the API, and imports nothing', async () => {
    await paste('Title,Status,Assignee\nLogo,Doing,Lena\n\nSite,Blocked,Nobody\n');
    answer = (body) => {
      const result = fine(body);
      result.rows[1].mistakes = [{ field: 'assignee', code: 'unknown_assignee', message: 'Nobody on the team is called that' }];
      return of(result);
    };
    await press('Check');

    expect(el().querySelector('[role="status"]')?.textContent).toBe('1 of 2 rows has a mistake. Nothing is imported until every row is right.');
    let rows = [...el().querySelectorAll('tbody tr')];
    expect(rows).toHaveLength(1);
    // The row's number in the spreadsheet, the empty one counted.
    expect(rows[0].querySelector('td')?.textContent).toBe('4');
    expect([...rows[0].querySelectorAll('.import-mistakes li')].map((li) => li.textContent)).toEqual([
      '"Blocked" is not a status. Use To do, In progress, In review or Done', 'Nobody on the team is called that',
    ]);
    expect(button('Import 2 tasks')).toBeUndefined();
    await expectNoAxeViolations(el());

    el().querySelector<HTMLInputElement>('input[type="checkbox"]')!.click();
    await fixture.whenStable();
    rows = [...el().querySelectorAll('tbody tr')];
    expect(rows).toHaveLength(2);

    // The text is still there to put right, and the columns stay as they were chosen.
    await press('Back');
    await choose('description', 'Status');
    await press('Back');
    expect(area().value).toContain('Site,Blocked,Nobody');
    await paste('Title,Status,Assignee\nLogo,Doing,Lena\nSite,Done,Lena');
    expect(picked('description')).toBe('Status (Doing)');
    answer = (body) => of(fine(body));
    await press('Check');
    expect(button('Import 2 tasks')).toBeDefined();
  }, 20_000);

  it('keeps the rows and the choices when a request fails, and when it is closed and opened again', async () => {
    await paste('Title\nLogo');
    answer = () => throwError(() => new HttpErrorResponse({ status: 409, error: { code: 'too_many_tasks', message: 'Too many tasks' } }));
    await press('Check');
    expect(alert()).toBe('Too many tasks');
    expect(heading()).toContain('which column is which');

    answer = (body) => of(fine(body));
    await press('Check');
    answer = () => throwError(() => new HttpErrorResponse({ status: 0 }));
    await press('Import 1 task');
    expect(alert()).toContain('The tasks may have been imported all the same');
    expect(button('Import 1 task').disabled).toBe(false);

    el().querySelector<HTMLButtonElement>('[aria-label="Close import"]')!.click();
    fixture.componentRef.setInput('open', false);
    await fixture.whenStable();
    expect(closed).toBe(1);
    fixture.componentRef.setInput('open', true);
    await fixture.whenStable();
    expect(button('Import 1 task')).toBeDefined();
    await press('Back');
    await press('Back');
    expect(area().value).toBe('Title\nLogo');
  });

  it('shows what is wrong when the project has changed since the check', async () => {
    await paste('Title,Assignee\nLogo,Lena');
    await press('Check');
    answer = (body) => {
      const result = fine(body, { imported: false });
      result.rows[0].mistakes = [{ field: 'assignee', code: 'unknown_assignee', message: 'Nobody is called Lena' }];
      return of(result);
    };
    await press('Import 1 task');
    expect(alert()).toBe('The project has changed since the check. Nothing was imported.');
    expect(el().querySelector('.import-mistakes')?.textContent).toContain('Nobody is called Lena');
    expect(imported).toEqual([]);
  });

  it('sends an import once, however often the button is pressed', async () => {
    await paste('Title\nLogo');
    await press('Check');
    const pending = new Subject<ImportResult>();
    answer = () => pending;
    await press('Import 1 task');
    expect(button('Importing…').disabled).toBe(true);
    button('Importing…').click();
    expect(sent).toHaveLength(2);
  });

  it('refuses what is no table, too long or empty, and says so', async () => {
    await press('Next');
    expect(alert()).toBe('Pick a file or paste some rows first.');
    await paste('Title,Due');
    expect(alert()).toBe('There is only a row with the names of the columns, and no task.');
    await paste('Title\nA\n"B');
    expect(alert()).toContain('The quote that opens in row 3 is never closed');
    await paste(`Title\n${'A\n'.repeat(1001)}`);
    expect(alert()).toBe('There are 1001 rows. Up to 1000 can be imported at a time, so split them.');
    expect(area().value).toHaveLength(2 * 1001 + 6);
    expect(heading()).toBe('Import tasks');
  });

  it('reads a file that is picked, in the encoding it has', async () => {
    const pick = async (name: string, bytes: number[]) => {
      const input = el().querySelector<HTMLInputElement>('#import-file')!;
      Object.defineProperty(input, 'files', { configurable: true, value: [new File([new Uint8Array(bytes)], name)] });
      input.dispatchEvent(new Event('change'));
      await new Promise((resolve) => setTimeout(resolve, 20));
      await fixture.whenStable();
    };
    await pick('plan.xlsx', [0x50, 0x4b, 3, 4]);
    expect(alert()).toContain('plan.xlsx is a workbook and not a CSV file');

    // "Title;Due", then "Café;", with the é of Windows-1252.
    await pick('plan.csv', [...'Title;Due\r\nCaf'].map((c) => c.charCodeAt(0)).concat(0xe9, 0x3b));
    expect(heading()).toContain('which column is which');
    expect(el().textContent).toContain('1 row in plan.csv.');
    expect(picked('title')).toBe('Title (Café)');
  });

  it('lets the delimiter and the first row be put right', async () => {
    await paste('Logo;2026-03-02\nSite;2026-03-03');
    // No name it knows, so the first row is a task.
    expect(picked('title')).toBe('Column 1 (Logo)');
    expect(el().textContent).toContain('2 rows');
    el().querySelector<HTMLInputElement>('input[type="checkbox"]')!.click();
    await fixture.whenStable();
    expect(picked('title')).toBe('Logo (Site)');
    await choose('delimiter', 'Comma');
    expect(picked('title')).toBe('Column 1 (Logo;2026-03-02)');
  });
});
