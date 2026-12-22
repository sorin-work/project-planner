import { BulkTaskChange, Member, Phase, Priority, Task, TaskStatus } from '../../core/models';
import { TaskBulkEdit } from '../../core/task.api';
import { PRIORITIES, PRIORITY_LABELS, TASK_STATUSES, TASK_STATUS_LABELS } from '../../shared/format';

/** The most tasks the API changes in one go. */
export const MAX_SELECTED = 200;
/** The furthest a task is moved in one go, in working days. */
export const MAX_SHIFT_DAYS = 3650;

/**
 * The tasks that can be ticked, in the order they are on screen. A row that is only there
 * because its subtask passes the filter has no box: it is not what was asked for.
 */
export function selectableIds(groups: { rows: { task: Task; context: boolean }[] }[]): number[] {
  return groups.flatMap((group) => group.rows.filter((row) => !row.context).map((row) => row.task.id));
}

/**
 * The selection after a click on the box of {@code id}, which is now {@code on}. With a
 * {@code from} (the box clicked before, with Shift held now) everything between the two takes
 * the same state. A {@code from} that is no longer on screen does not make a range.
 */
export function pick(selected: ReadonlySet<number>, shown: number[], id: number, on: boolean, from: number | null = null): Set<number> {
  const a = from === null ? -1 : shown.indexOf(from);
  const b = shown.indexOf(id);
  const range = a === -1 || b === -1 ? [id] : shown.slice(Math.min(a, b), Math.max(a, b) + 1);
  const next = new Set(selected);
  range.forEach((each) => (on ? next.add(each) : next.delete(each)));
  return next;
}

/** The selection without what is no longer on screen, so that nothing is changed that nobody sees. */
export function keepShown(selected: ReadonlySet<number>, shown: number[]): ReadonlySet<number> {
  const kept = shown.filter((id) => selected.has(id));
  return kept.length === selected.size ? selected : new Set(kept);
}

export type EditKind = 'status' | 'assignee' | 'priority' | 'phase' | 'shift';

export const EDIT_KINDS: { kind: EditKind; label: string }[] = [
  { kind: 'status', label: 'Set status' },
  { kind: 'assignee', label: 'Assign to' },
  { kind: 'priority', label: 'Set priority' },
  { kind: 'phase', label: 'Move to phase' },
  { kind: 'shift', label: 'Move by working days' },
];

/** What can be picked for a kind of change. Moving by days has a number field instead. */
export function editOptions(kind: EditKind, team: Member[], phases: Phase[]): { value: string; label: string }[] {
  switch (kind) {
    case 'status':
      return TASK_STATUSES.map((s) => ({ value: s, label: TASK_STATUS_LABELS[s] }));
    case 'priority':
      return PRIORITIES.map((p) => ({ value: p, label: PRIORITY_LABELS[p] }));
    case 'assignee':
      return [{ value: 'none', label: 'Nobody' }, ...team.map((m) => ({ value: String(m.userId), label: m.name }))];
    case 'phase':
      return [{ value: 'none', label: 'No phase' }, ...phases.map((p) => ({ value: String(p.id), label: p.name }))];
    case 'shift':
      return [];
  }
}

/** The change as the API takes it, or null while nothing usable is picked or typed. */
export function editFor(kind: EditKind, value: string): TaskBulkEdit | null {
  const text = value.trim();
  if (!text) {
    return null;
  }
  switch (kind) {
    case 'status':
      return { status: text as TaskStatus };
    case 'priority':
      return { priority: text as Priority };
    case 'assignee':
      return text === 'none' ? { clearAssignee: true } : { assigneeId: Number(text) };
    case 'phase':
      return text === 'none' ? { clearPhase: true } : { phaseId: Number(text) };
    case 'shift': {
      const days = Number(text);
      return Number.isInteger(days) && days !== 0 && Math.abs(days) <= MAX_SHIFT_DAYS ? { shiftDays: days } : null;
    }
  }
}

function count(n: number, what: string): string {
  return `${n} ${what}${n === 1 ? '' : 's'}`;
}

/** The first few by name, so that the line stays readable: "A, B, C, D, E and 12 more". */
function titles(tasks: { title: string }[]): string {
  const named = tasks.slice(0, 5).map((t) => t.title).join(', ');
  return tasks.length > 5 ? `${named} and ${tasks.length - 5} more` : named;
}

/**
 * What is asked before a delete. The subtasks of a chosen task go with it, whether they are
 * chosen, on screen or neither, so all of them are counted.
 */
export function deleteQuestion(tasks: Task[], selected: ReadonlySet<number>): string {
  const parents = tasks.filter((t) => !t.parentId && selected.has(t.id));
  const subtasks = tasks.filter((t) => t.parentId && (selected.has(t.id) || selected.has(t.parentId)));
  const what = [parents.length ? count(parents.length, 'task') : '', subtasks.length ? count(subtasks.length, 'subtask') : ''];
  return `Delete ${what.filter(Boolean).join(' and ')}? This can't be undone.`;
}

/** What the change did, for the line under the bar. {@code asked} is how many tasks were chosen. */
export function editSummary(edit: TaskBulkEdit, result: BulkTaskChange, asked: number): string {
  if (edit.delete) {
    return `Deleted ${count(result.deleted.length, 'task')}${result.deleted.length > asked ? ', subtasks included' : ''}.`;
  }
  const changed = result.changed.length;
  const same = asked - changed - result.withoutDates.length;
  const parts = [
    changed ? `${edit.shiftDays ? 'Moved' : 'Changed'} ${count(changed, 'task')}.` : `No task was ${edit.shiftDays ? 'moved' : 'changed'}.`,
  ];
  if (same > 0) {
    parts.push(`${same} ${same === 1 ? 'was' : 'were'} like that already.`);
  }
  if (result.rescheduled.length) {
    parts.push(`Pushed back ${count(result.rescheduled.length, 'dependent task')}: ${titles(result.rescheduled)}.`);
  }
  if (result.withoutDates.length) {
    parts.push(`Left out, without dates: ${titles(result.withoutDates)}.`);
  }
  return parts.join(' ');
}
