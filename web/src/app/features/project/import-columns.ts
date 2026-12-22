import { CsvRow } from './csv-reader';
import { readStatus } from './import-values';

/** What a column of the file can be. */
export type ImportField =
  | 'title'
  | 'description'
  | 'phase'
  | 'parent'
  | 'assignee'
  | 'status'
  | 'priority'
  | 'estimate'
  | 'start'
  | 'due'
  | 'milestone';

export const IMPORT_FIELDS: { field: ImportField; label: string }[] = [
  { field: 'title', label: 'Title' },
  { field: 'description', label: 'Description' },
  { field: 'phase', label: 'Phase' },
  { field: 'parent', label: 'Parent task' },
  { field: 'assignee', label: 'Assignee' },
  { field: 'status', label: 'Status' },
  { field: 'priority', label: 'Priority' },
  { field: 'estimate', label: 'Estimate' },
  { field: 'start', label: 'Start date' },
  { field: 'due', label: 'Due date' },
  { field: 'milestone', label: 'Milestone' },
];

/** Which column, counted from 0, each field is read from. A field that is not in it is not imported. */
export type ColumnMap = Partial<Record<ImportField, number>>;

/**
 * What the columns are called in spreadsheets and in the exports of Trello, Asana, Jira and
 * MS Project, without spaces and signs. The names that say it best come first: a file from
 * Asana has "Assignee" and "Assignee Email", and the address is the safer one.
 */
const NAMES: Record<ImportField, string[]> = {
  title: ['title', 'taskname', 'cardname', 'summary', 'task', 'tasktitle', 'name', 'subject', 'issue', 'todo', 'item', 'activity'],
  description: ['description', 'carddescription', 'taskdescription', 'notes', 'details', 'note', 'comments'],
  phase: ['phase', 'phasename', 'stage', 'epic', 'epicname', 'group', 'category'],
  parent: ['parenttask', 'parentsummary', 'parent', 'parenttitle', 'parentname', 'subtaskof'],
  assignee: ['assigneeemail', 'assignee', 'assignedto', 'owner', 'responsible', 'members', 'member', 'assigned', 'resourcenames', 'resource', 'who'],
  status: ['status', 'taskstatus', 'state', 'progress'],
  priority: ['priority', 'prio', 'importance'],
  estimate: ['estimate', 'estimatehours', 'estimatedhours', 'estimateh', 'estimatedtime', 'hours', 'effort', 'work', 'timeestimate', 'originalestimate'],
  start: ['startdate', 'start', 'startson', 'from', 'begin', 'begins', 'plannedstart'],
  due: ['duedate', 'due', 'dueon', 'enddate', 'end', 'finish', 'finishdate', 'deadline', 'to', 'plannedend', 'plannedfinish'],
  milestone: ['milestone', 'ismilestone'],
};

/** Trello's lists and Asana's sections: the columns of a board for some, the parts of the plan for others. */
const LISTS = ['listname', 'list', 'sectioncolumn', 'section', 'column'];

const plain = (name: string) => name.toLowerCase().replace(/[^\p{L}\p{N}]/gu, '');

/** Whether the first row names the columns rather than being the first task. */
export function looksLikeHeader(first: CsvRow | undefined): boolean {
  const known = new Set([...Object.values(NAMES).flat(), ...LISTS]);
  return !!first && first.cells.some((cell) => known.has(plain(cell)));
}

/**
 * Finds the column of each field by its name. The title comes first: it is the one that has
 * to be there, and "Task" or "Name" would otherwise go to nothing.
 */
export function guessColumns(header: string[], rows: CsvRow[]): ColumnMap {
  const names = header.map(plain);
  const map: ColumnMap = {};
  const taken = new Set<number>();
  const take = (field: ImportField, column: number) => {
    if (column >= 0 && map[field] === undefined && !taken.has(column)) {
      map[field] = column;
      taken.add(column);
    }
  };
  for (const { field } of IMPORT_FIELDS) {
    for (const name of NAMES[field]) {
      take(field, names.findIndex((n, i) => n === name && !taken.has(i)));
    }
  }
  const list = LISTS.map((name) => names.indexOf(name)).find((column) => column >= 0) ?? -1;
  if (list >= 0) {
    // "To do, Doing, Done" are statuses. Anything else in there would be a mistake as a status and is a fine phase.
    const used = rows.map((row) => (row.cells[list] ?? '').trim()).filter(Boolean);
    take(used.length > 0 && used.every((cell) => readStatus(cell) !== null) ? 'status' : 'phase', list);
  }
  if (map.title === undefined) {
    // Without a name that says so, the title is the first column that is not something else.
    take('title', header.findIndex((_, i) => !taken.has(i)));
  }
  return map;
}
