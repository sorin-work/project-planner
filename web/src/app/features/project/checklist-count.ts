import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { Task } from '../../core/models';

/** "✓ 3/5" on a card or in a row: how much of the task's checklist is ticked. Nothing for a task without one. */
@Component({
  selector: 'app-checklist-count',
  template: `
    @if (task().checklistTotal; as total) {
      <span class="small muted nowrap" title="Checklist items done">
        <span aria-hidden="true">✓ {{ task().checklistDone ?? 0 }}/{{ total }}</span>
        <span class="sr-only">{{ task().checklistDone ?? 0 }} of {{ total }} checklist items done</span>
      </span>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ChecklistCount {
  readonly task = input.required<Pick<Task, 'checklistDone' | 'checklistTotal'>>();
}
