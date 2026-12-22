import { ImportMistake, ImportRow } from '../../core/models';
import { CsvRow } from './csv-reader';
import { ColumnMap, ImportField } from './import-columns';
import { DateOrder, readDate } from './import-dates';
import { EstimateUnit, readEstimate, readPriority, readStatus, readYesNo } from './import-values';

/** A row of the file, ready to be sent, with what could not be read of it. */
export interface ReadRow {
  /** The number of the row in the spreadsheet. */
  number: number;
  body: ImportRow;
  mistakes: ImportMistake[];
}

export interface ReadOptions {
  columns: ColumnMap;
  dateOrder: DateOrder;
  estimateUnit: EstimateUnit;
}

/** The most characters of a cell that a message repeats. */
const MAX_QUOTED = 60;
const quoted = (text: string) => `"${text.length > MAX_QUOTED ? `${text.slice(0, MAX_QUOTED - 1)}…` : text}"`;

/** The texts of a column that has any, for guessing what they are. */
export function valuesOf(rows: CsvRow[], column: number | undefined): string[] {
  return column === undefined ? [] : rows.map((row) => (row.cells[column] ?? '').trim()).filter(Boolean);
}

/**
 * Turns cells into typed values. What needs the project to be judged (the phase, the parent,
 * the person, the limits) goes to the API as text and comes back with its mistakes. A value
 * that can't be read is left out of the row and is a mistake, never a guess.
 */
export function readRows(rows: CsvRow[], options: ReadOptions): ReadRow[] {
  return rows.map((row) => readRow(row, options));
}

function readRow(row: CsvRow, { columns, dateOrder, estimateUnit }: ReadOptions): ReadRow {
  const mistakes: ImportMistake[] = [];
  const text = (field: ImportField): string | undefined => {
    const column = columns[field];
    return column === undefined ? undefined : (row.cells[column] ?? '').trim() || undefined;
  };
  /** Reads a cell that has something in it, and writes down what is wrong when that gives nothing. */
  const read = <T>(field: ImportField, name: keyof ImportRow, reader: (value: string) => T | null, wrong: (shown: string, value: string) => string) => {
    const value = text(field);
    if (value === undefined) {
      return undefined;
    }
    const result = reader(value);
    if (result === null) {
      mistakes.push({ field: name, code: 'unreadable', message: wrong(quoted(value), value) });
      return undefined;
    }
    return result;
  };
  const date = (field: ImportField, name: keyof ImportRow) =>
    read(field, name, (value) => readDate(value, dateOrder),
      (value) => `${value} is not a date ${dateOrder === 'DMY' ? 'with the day first' : 'with the month first'}`);

  const body: ImportRow = {
    title: text('title') ?? '',
    description: text('description'),
    phase: text('phase'),
    parent: text('parent'),
    assignee: text('assignee'),
    status: read('status', 'status', readStatus, (value) => `${value} is not a status. Use To do, In progress, In review or Done`),
    priority: read('priority', 'priority', readPriority, (value) => `${value} is not a priority. Use Low, Medium, High or Urgent`),
    estimateHours: read('estimate', 'estimateHours', (value) => {
      const hours = readEstimate(value, estimateUnit);
      return hours === 'THOUSANDS' ? null : hours;
    }, (shown, value) => (readEstimate(value) === 'THOUSANDS'
      ? `${shown} can be thousands or a decimal. Write it with fewer or no digits after the sign`
      : `${shown} is not a number of hours`)),
    startDate: date('start', 'startDate'),
    dueDate: date('due', 'dueDate'),
    milestone: read('milestone', 'milestone', readYesNo, (value) => `${value} does not say whether it is a milestone. Use yes or no`),
  };
  // Jira writes the word where others leave the cell empty.
  if (body.assignee?.toLowerCase() === 'unassigned') {
    body.assignee = undefined;
  }
  return { number: row.number, body, mistakes };
}
