import { CsvReader } from './csv-reader';
import { guessColumns, looksLikeHeader } from './import-columns';

/** The guess for a file, as field names to column names. */
function guess(text: string): Record<string, string> {
  const [first, ...rows] = new CsvReader(text).rows;
  return Object.fromEntries(Object.entries(guessColumns(first.cells, rows)).map(([field, column]) => [field, first.cells[column]]));
}

describe('guessColumns', () => {
  it('knows a plain spreadsheet, whatever the spelling', () => {
    expect(guess('TASK NAME;Phase;Assigned to;Estimate (h);Start_date;End date;Notes;Milestone?\nA')).toEqual({
      title: 'TASK NAME', phase: 'Phase', assignee: 'Assigned to', estimate: 'Estimate (h)', start: 'Start_date', due: 'End date',
      description: 'Notes', milestone: 'Milestone?',
    });
  });

  it('knows an export of Asana, where the address is better than the name', () => {
    expect(guess('Task ID,Created At,Completed At,Last Modified,Name,Section/Column,Assignee,Assignee Email,Start Date,Due Date,Tags,Notes,Projects,Parent task\n'
      + '1,,,,Logo,Branding,Lena,lena@example.com')).toEqual({
      title: 'Name', phase: 'Section/Column', assignee: 'Assignee Email', start: 'Start Date', due: 'Due Date', description: 'Notes', parent: 'Parent task',
    });
  });

  it('knows an export of Trello, where a list is a status or a phase', () => {
    const header = 'Card ID,Card Name,Card URL,Card Description,Labels,Members,Due Date,List ID,List Name,Board ID,Board Name';
    expect(guess(`${header}\n1,Logo,,,,,,7,Doing,,\n2,Site,,,,,,8,To Do,,`)).toEqual({
      title: 'Card Name', description: 'Card Description', assignee: 'Members', due: 'Due Date', status: 'List Name',
    });
    expect(guess(`${header}\n1,Logo,,,,,,7,Doing,,\n2,Site,,,,,,8,Ideas,,`)).toMatchObject({ phase: 'List Name' });
  });

  it('knows an export of Jira, where the parent key is no title', () => {
    expect(guess('Summary,Issue key,Issue Type,Status,Project name,Priority,Assignee,Reporter,Due date,Description,Original estimate,Parent,Parent summary\nA')).toEqual({
      title: 'Summary', status: 'Status', priority: 'Priority', assignee: 'Assignee', due: 'Due date', description: 'Description',
      estimate: 'Original estimate', parent: 'Parent summary',
    });
  });

  it('takes the first column that is nothing else for the title', () => {
    expect(guess('Due;Aufgabe;Status\n1;A;Done')).toEqual({ due: 'Due', title: 'Aufgabe', status: 'Status' });
  });

  it('gives no column to two fields', () => {
    expect(guess('Task,Name,Due\nA')).toEqual({ title: 'Task', due: 'Due' });
    expect(guess('Title,Title\nA')).toEqual({ title: 'Title' });
  });
});

describe('looksLikeHeader', () => {
  it('needs one name it knows', () => {
    const first = (text: string) => new CsvReader(text).rows[0];
    expect(looksLikeHeader(first('Title,Foo'))).toBe(true);
    expect(looksLikeHeader(first('Design the logo,2026-03-02'))).toBe(false);
    expect(looksLikeHeader(first(''))).toBe(false);
  });
});
