import { ChangeDetectionStrategy, Component, ElementRef, computed, inject, input, output, signal, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { messageOf } from '../../core/errors';
import { TaskBulkEdit } from '../../core/task.api';
import { Announce } from '../../shared/announce';
import { ProjectStore } from './project.store';
import { EDIT_KINDS, EditKind, MAX_SELECTED, MAX_SHIFT_DAYS, deleteQuestion, editFor, editOptions, editSummary } from './task-selection';

/**
 * The bar above the task list: ticks all that are shown, says how many are ticked, and
 * changes them in one go. A change is picked first and sent with a button, so that going
 * through a select with the arrow keys does not change two hundred tasks on the way.
 */
@Component({
  selector: 'app-bulk-bar',
  imports: [FormsModule, Announce],
  template: `
    <div #bar class="toolbar bulk-bar" role="group" aria-label="Change several tasks" tabindex="-1">
      <label>
        <input type="checkbox" [checked]="all()" [indeterminate]="selected().size > 0 && !all()" [disabled]="!shown().length"
          (change)="selectAll.emit($any($event.target).checked)" />
        Select all shown
      </label>
      <span class="small" role="status">{{ selected().size ? selected().size + ' selected' : '' }}</span>
      @if (selected().size) {
        <form (ngSubmit)="apply()">
          <select class="compact" name="kind" aria-label="What to change" [ngModel]="kind()" (ngModelChange)="setKind($event)">
            @for (k of kinds; track k.kind) {
              <option [value]="k.kind">{{ k.label }}</option>
            }
          </select>
          @if (kind() === 'shift') {
            <input type="number" class="compact" name="days" step="1" [min]="-maxDays" [max]="maxDays" placeholder="5 or -5"
              aria-label="Working days, negative for earlier" [ngModel]="value()" (ngModelChange)="setValue($event)" />
          } @else {
            <select class="compact" name="value" [attr.aria-label]="kindLabel()" [ngModel]="value()" (ngModelChange)="setValue($event)">
              <option value="">Choose…</option>
              @for (o of options(); track o.value) {
                <option [value]="o.value">{{ o.label }}</option>
              }
            </select>
          }
          <button type="submit" class="small primary" [disabled]="tooMany()">Apply</button>
        </form>
        <button type="button" class="small danger" [disabled]="tooMany()" (click)="remove()">Delete</button>
        <button type="button" class="link small" (click)="clear()">Clear selection</button>
      }
    </div>
    @if (tooMany()) {
      <p class="alert info" role="status">At most {{ max }} tasks can be changed at once. Narrow the list down with the filter.</p>
    }
    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
    @if (notice()) {
      <p class="alert info" role="status" [appAnnounce]="notice()">{{ notice() }}</p>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class BulkBar {
  private readonly store = inject(ProjectStore);

  readonly selected = input.required<ReadonlySet<number>>();
  /** The ids that can be ticked, as they are on screen. */
  readonly shown = input.required<number[]>();
  readonly selectAll = output<boolean>();

  private readonly bar = viewChild.required<ElementRef<HTMLElement>>('bar');

  protected readonly kinds = EDIT_KINDS;
  protected readonly max = MAX_SELECTED;
  protected readonly maxDays = MAX_SHIFT_DAYS;
  protected readonly kind = signal<EditKind>('status');
  protected readonly value = signal('');
  protected readonly error = signal<string | null>(null);
  protected readonly notice = signal<string | null>(null);
  private sending = false;

  protected readonly all = computed(() => this.shown().length > 0 && this.selected().size === this.shown().length);
  protected readonly tooMany = computed(() => this.selected().size > MAX_SELECTED);
  protected readonly kindLabel = computed(() => EDIT_KINDS.find((k) => k.kind === this.kind())?.label);
  protected readonly options = computed(() => editOptions(this.kind(), this.store.team(), this.store.phases()));

  setKind(kind: EditKind): void {
    this.kind.set(kind);
    this.value.set('');
  }

  /** A number field gives a number, or null while it is empty. */
  setValue(value: string | number | null): void {
    this.value.set(value === null ? '' : String(value));
  }

  apply(): void {
    const edit = editFor(this.kind(), this.value());
    if (edit) {
      this.send(edit);
    } else {
      this.notice.set(null);
      this.error.set(this.kind() === 'shift' ? 'Type a whole number of working days, negative for earlier.' : 'Choose a value first.');
    }
  }

  remove(): void {
    if (!this.sending && confirm(deleteQuestion(this.store.tasks(), this.selected()))) {
      this.send({ delete: true });
    }
  }

  clear(): void {
    this.selectAll.emit(false);
    this.keepFocus();
  }

  private send(edit: TaskBulkEdit): void {
    // The buttons are not turned off meanwhile: one that is turned off loses the focus.
    if (this.sending || this.tooMany() || !this.selected().size) {
      return;
    }
    const ids = [...this.selected()];
    this.sending = true;
    this.error.set(null);
    this.notice.set(null);
    this.store.changeTasks(ids, edit).subscribe({
      next: (result) => {
        this.sending = false;
        // Emptied, so that pressing Enter once more does not move everything again.
        this.value.set('');
        this.notice.set(editSummary(edit, result, ids.length));
        this.keepFocus();
      },
      error: (err: unknown) => {
        this.sending = false;
        this.error.set(messageOf(err));
      },
    });
  }

  /** The buttons go when nothing is selected any more. The focus then stays on the bar instead of being lost. */
  private keepFocus(): void {
    setTimeout(() => {
      if (!document.activeElement || document.activeElement === document.body) {
        this.bar().nativeElement.focus();
      }
    });
  }
}
