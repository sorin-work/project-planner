import { BulkTaskChange, Member, Phase, Task } from '../../core/models';
import { applyBulk } from './project.store';
import { filterRows, NO_FILTER } from './task-filter';
import { deleteQuestion, editFor, editOptions, editSummary, keepShown, pick, selectableIds } from './task-selection';

function task(id: number, extra: Partial<Task> = {}): Task {
  return {
    id, projectId: 1, title: `Task ${id}`, status: 'TODO', priority: 'MEDIUM', milestone: false, position: 0,
    createdAt: '', updatedAt: '', predecessors: [], subtaskCount: 0, loggedHours: 0, ...extra,
  };
}

const nothing: BulkTaskChange = { changed: [], rescheduled: [], deleted: [], withoutDates: [] };

describe('picking tasks', () => {
  const shown = [5, 3, 9, 1, 7];

  it('ticks and unticks one', () => {
    expect([...pick(new Set([3]), shown, 9, true)]).toEqual([3, 9]);
    expect([...pick(new Set([3, 9]), shown, 3, false)]).toEqual([9]);
  });

  it('takes the range as it is on screen, in either direction, and gives all of it the same state', () => {
    expect([...pick(new Set([3]), shown, 1, true, 3)]).toEqual([3, 9, 1]);
    expect([...pick(new Set([1]), shown, 5, true, 1)].sort()).toEqual([1, 3, 5, 9]);
    expect([...pick(new Set(shown), shown, 1, false, 3)]).toEqual([5, 7]);
  });

  it('makes no range from a box that is gone', () => {
    expect([...pick(new Set(), shown, 9, true, 42)]).toEqual([9]);
  });

  it('drops what is no longer shown, and is the same selection when nothing is', () => {
    const selected = new Set([3, 1]);
    expect([...keepShown(selected, [5, 3])]).toEqual([3]);
    expect(keepShown(selected, shown)).toBe(selected);
  });

  it('leaves out a parent that is only shown for its subtask', () => {
    const rows = [{ task: task(1), depth: 0 }, { task: task(2, { parentId: 1, title: 'Form' }), depth: 1 }, { task: task(3), depth: 0 }];
    expect(selectableIds([{ rows: filterRows(rows, { ...NO_FILTER, text: 'form' }, undefined) }])).toEqual([2]);
    expect(selectableIds([{ rows: filterRows(rows, NO_FILTER, undefined) }])).toEqual([1, 2, 3]);
  });
});

describe('the change that is sent', () => {
  it('has exactly one field', () => {
    expect(editFor('status', 'DONE')).toEqual({ status: 'DONE' });
    expect(editFor('priority', 'HIGH')).toEqual({ priority: 'HIGH' });
    expect(editFor('assignee', '7')).toEqual({ assigneeId: 7 });
    expect(editFor('assignee', 'none')).toEqual({ clearAssignee: true });
    expect(editFor('phase', '11')).toEqual({ phaseId: 11 });
    expect(editFor('phase', 'none')).toEqual({ clearPhase: true });
    expect(editFor('shift', '-10')).toEqual({ shiftDays: -10 });
  });

  it('is none while nothing usable is picked', () => {
    expect(editFor('status', '')).toBeNull();
    for (const days of ['', ' ', '0', '1.5', 'x', '3651']) {
      expect(editFor('shift', days)).toBeNull();
    }
  });

  it('offers nobody and no phase', () => {
    const team = [{ userId: 7, name: 'Tom' } as Member];
    const phases = [{ id: 11, name: 'Launch' } as Phase];
    expect(editOptions('assignee', team, phases).map((o) => o.value)).toEqual(['none', '7']);
    expect(editOptions('phase', team, phases).map((o) => o.label)).toEqual(['No phase', 'Launch']);
    expect(editOptions('status', team, phases)).toHaveLength(4);
  });
});

describe('what is said', () => {
  const tasks = [task(1), task(2, { parentId: 1 }), task(3, { parentId: 1 }), task(4), task(5, { parentId: 4 })];

  it('counts the subtasks that go along, chosen or not, each once', () => {
    expect(deleteQuestion(tasks, new Set([1, 2]))).toBe("Delete 1 task and 2 subtasks? This can't be undone.");
    expect(deleteQuestion(tasks, new Set([1, 4]))).toBe("Delete 2 tasks and 3 subtasks? This can't be undone.");
    expect(deleteQuestion(tasks, new Set([5]))).toBe("Delete 1 subtask? This can't be undone.");
    expect(deleteQuestion([task(1)], new Set([1]))).toBe("Delete 1 task? This can't be undone.");
  });

  it('says what moved, what was pushed and what was left out', () => {
    const result = { ...nothing, changed: [task(1), task(2)], rescheduled: [task(4)], withoutDates: [{ id: 3, title: 'Someday' }] };
    expect(editSummary({ shiftDays: 5 }, result, 3)).toBe(
      'Moved 2 tasks. Pushed back 1 dependent task: Task 4. Left out, without dates: Someday.',
    );
    const many = [1, 2, 3, 4, 5, 6, 7].map((id) => task(id));
    expect(editSummary({ shiftDays: 5 }, { ...nothing, changed: [task(9)], rescheduled: many }, 1)).toBe(
      'Moved 1 task. Pushed back 7 dependent tasks: Task 1, Task 2, Task 3, Task 4, Task 5 and 2 more.',
    );
  });

  it('says what was like that already, and how many were deleted', () => {
    expect(editSummary({ status: 'DONE' }, { ...nothing, changed: [task(1)] }, 3)).toBe('Changed 1 task. 2 were like that already.');
    expect(editSummary({ status: 'DONE' }, nothing, 1)).toBe('No task was changed. 1 was like that already.');
    expect(editSummary({ delete: true }, { ...nothing, deleted: [1, 2, 3] }, 1)).toBe('Deleted 3 tasks, subtasks included.');
    expect(editSummary({ delete: true }, { ...nothing, deleted: [1] }, 1)).toBe('Deleted 1 task.');
  });
});

describe('the tasks after a change to several', () => {
  const link = { id: 9, predecessorId: 3, successorId: 4, lagDays: 0, type: 'FS' as const };
  const plan = [task(1, { subtaskCount: 2 }), task(2, { parentId: 1 }), task(3, { parentId: 1 }), task(4, { predecessors: [link] })];

  it('puts the new versions in place', () => {
    const next = applyBulk(plan, { ...nothing, changed: [task(2, { parentId: 1, status: 'DONE' })], rescheduled: [task(4, { startDate: '2026-03-02' })] });
    expect(next.map((t) => t.id)).toEqual([1, 2, 3, 4]);
    expect(next[1].status).toBe('DONE');
    expect(next[3].startDate).toBe('2026-03-02');
  });

  it('takes the deleted ones out of the links and the count of subtasks', () => {
    const next = applyBulk(plan, { ...nothing, deleted: [3] });
    expect(next.map((t) => t.id)).toEqual([1, 2, 4]);
    expect(next[0].subtaskCount).toBe(1);
    expect(next[2].predecessors).toEqual([]);
  });
});
