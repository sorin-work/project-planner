import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { messageOf } from '../../core/errors';
import { LabelApi } from '../../core/label.api';
import { TaskLabel } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { LabelChips } from '../../shared/label-chips';
import { LabelPicker } from '../../shared/label-picker';
import { ProjectStore } from './project.store';

/** The labels of a task in its panel: chips for everybody, and a list to tick for the team. */
@Component({
  selector: 'app-task-labels',
  imports: [LabelChips, LabelPicker],
  template: `
    @if (chips().length) {
      <app-label-chips [labels]="chips()" />
    } @else if (!org.isTeam()) {
      <span class="muted">None</span>
    }
    @if (org.isTeam()) {
      <app-label-picker [options]="options() ?? chips()" [selected]="selected()" [text]="chips().length ? 'Change labels' : 'Add labels'"
        legend="Labels of this task" [emptyText]="emptyText()" (opened)="load()" (changed)="choose($event)" />
    }
    @if (error()) {
      <p class="alert error" role="alert">{{ error() }}</p>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaskLabels {
  readonly taskId = input.required<number>();

  protected readonly org = inject(OrgContext);
  private readonly store = inject(ProjectStore);
  private readonly api = inject(LabelApi);

  /** The organisation's labels, asked for when the list is opened. Null until then. */
  protected readonly options = signal<TaskLabel[] | null>(null);
  private readonly failure = signal<{ taskId: number; message: string } | null>(null);
  protected readonly error = computed(() => (this.failure()?.taskId === this.taskId() ? this.failure()!.message : null));

  /** What was ticked per task and is not saved yet. */
  private readonly wanted = signal<ReadonlyMap<number, number[]>>(new Map());
  private readonly sending = new Set<number>();

  private readonly labels = computed(() => this.store.byId().get(this.taskId())?.labels ?? []);
  protected readonly selected = computed(() => this.wanted().get(this.taskId()) ?? this.labels().map((l) => l.id));
  /** The labels as ticked, at once and not only when they are saved. */
  protected readonly chips = computed(() => {
    const known = new Map([...this.labels(), ...(this.options() ?? [])].map((l) => [l.id, l]));
    return this.selected()
      .flatMap((id) => known.get(id) ?? [])
      .sort((a, b) => a.name.localeCompare(b.name));
  });
  protected readonly emptyText = computed(() =>
    this.options() === null ? 'Loading…' : 'There are no labels yet. Owners and managers make them in Settings.',
  );

  load(): void {
    const orgId = this.store.project()?.organisationId;
    if (orgId === undefined) {
      return;
    }
    this.api.list(orgId).subscribe({
      next: (labels) => this.options.set(labels),
      error: (err: unknown) => this.fail(this.taskId(), err),
    });
  }

  /**
   * A change sends all labels of the task, so two of them must not overtake each other: while
   * one is on its way the next one waits, and only the last of those that waited is sent.
   */
  choose(ids: number[]): void {
    const taskId = this.taskId();
    this.failure.set(null);
    this.wanted.update((all) => new Map(all).set(taskId, ids));
    if (!this.sending.has(taskId)) {
      this.send(taskId, ids);
    }
  }

  private send(taskId: number, ids: number[]): void {
    this.sending.add(taskId);
    this.store.updateTask(taskId, { labelIds: ids }).subscribe({
      next: () => {
        this.sending.delete(taskId);
        const latest = this.wanted().get(taskId);
        if (latest && latest !== ids) {
          this.send(taskId, latest);
        } else {
          this.forget(taskId);
        }
      },
      error: (err: unknown) => {
        this.sending.delete(taskId);
        this.forget(taskId);
        this.fail(taskId, err);
        // A label may have been deleted since the page was loaded. It would be sent along every time.
        this.store.reloadTasks();
        this.load();
      },
    });
  }

  private forget(taskId: number): void {
    this.wanted.update((all) => {
      const rest = new Map(all);
      rest.delete(taskId);
      return rest;
    });
  }

  private fail(taskId: number, err: unknown): void {
    this.failure.set({ taskId, message: messageOf(err) });
  }
}
