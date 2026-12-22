import { CsvReader } from './csv-reader';
import { readRows } from './import-rows';

const read = (text: string, columns: Parameters<typeof readRows>[1]['columns']) =>
  readRows(new CsvReader(text).rows, { columns, dateOrder: 'DMY', estimateUnit: 'HOURS' });

describe('readRows', () => {
  it('reads typed values and leaves out what is empty or not in the file', () => {
    const [row] = read('Logo;1,5;03.04.2026;;High;doing;yes;Lena', { title: 0, estimate: 1, start: 2, due: 3, priority: 4, status: 5, milestone: 6, assignee: 7 });
    expect(row.mistakes).toEqual([]);
    expect(JSON.parse(JSON.stringify(row.body))).toEqual({
      title: 'Logo', estimateHours: 1.5, startDate: '2026-04-03', priority: 'HIGH', status: 'IN_PROGRESS', milestone: true, assignee: 'Lena',
    });
  });

  it('says what it could not read, with the row of the spreadsheet, and guesses nothing', () => {
    const rows = read('A,ok,,\n\nB,soon,Blocked,"1,500"', { title: 0, due: 1, status: 2, estimate: 3 });
    expect(rows[1].number).toBe(3);
    expect(rows[1].body).toMatchObject({ title: 'B', dueDate: undefined, status: undefined, estimateHours: undefined });
    expect(rows[1].mistakes.map((m) => m.field)).toEqual(['status', 'estimateHours', 'dueDate']);
    expect(rows[1].mistakes[0].message).toBe('"Blocked" is not a status. Use To do, In progress, In review or Done');
    expect(rows[1].mistakes[1].message).toContain('can be thousands or a decimal');
    expect(rows[1].mistakes[2].message).toBe('"soon" is not a date with the day first');
  });

  it('reads a row that ends early, and one without a title', () => {
    const rows = read('A,x,y\nB\n,x', { title: 0, description: 2, phase: 1 });
    expect(rows[1].body).toMatchObject({ title: 'B', description: undefined, phase: undefined });
    // The API says that a title is missing.
    expect(rows[2]).toMatchObject({ body: { title: '' }, mistakes: [] });
  });

  it('knows that nobody is nobody', () => {
    expect(read('A,Unassigned', { title: 0, assignee: 1 })[0].body.assignee).toBeUndefined();
  });
});
