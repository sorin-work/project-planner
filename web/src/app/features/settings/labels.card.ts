import { ChangeDetectionStrategy, Component, ElementRef, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Announcer } from '../../core/announcer';
import { messageOf } from '../../core/errors';
import { LabelApi } from '../../core/label.api';
import { Label, LabelColor } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { LABEL_COLORS } from '../../shared/label-chips';

/** "3 tasks", for the list and for the question before a label is deleted. */
export function taskCountText(count: number): string {
  return count === 0 ? 'no tasks' : count === 1 ? '1 task' : `${count} tasks`;
}

/** What is asked before a label is deleted: on how many tasks it is, in all projects. */
export function deleteQuestion(label: Label): string {
  return label.taskCount === 0
    ? `Delete the label "${label.name}"? It is on no task.`
    : `Delete the label "${label.name}"? It is on ${taskCountText(label.taskCount)} and comes off ${label.taskCount === 1 ? 'it' : 'all of them'}.`;
}

/** The organisation's labels, for owners and managers. Everybody on the team puts them on tasks. */
@Component({
  selector: 'app-labels-card',
  imports: [FormsModule],
  template: `
    <section class="card" aria-labelledby="labels-title">
      <h2 id="labels-title" #heading tabindex="-1">Labels</h2>
      <p class="muted small">For tasks, the same ones in every project. Everybody on the team can put them on a task.</p>
      @if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
      <form class="form-grid" (ngSubmit)="add()">
        <div class="field"><label for="l-name">Name</label>
          <input id="l-name" name="labelName" [(ngModel)]="name" maxlength="40" required /></div>
        <div class="field"><label for="l-color">Colour</label>
          <select id="l-color" name="labelColor" [(ngModel)]="color">
            @for (c of colors; track c.color) { <option [value]="c.color">{{ c.name }}</option> }
          </select></div>
        <div class="actions span-2"><button type="submit" class="primary" [disabled]="!name.trim()">Add label</button></div>
      </form>
      @if (labels().length) {
        <ul class="calendar-list">
          @for (label of labels(); track label.id) {
            <li>
              @if (editing()?.id === label.id) {
                <form class="label-edit" (ngSubmit)="save(label)" (keydown.escape)="stopEditing(label.id)">
                  <input name="editName" [id]="'label-name-' + label.id" [(ngModel)]="editName" maxlength="40" required
                    [attr.aria-label]="'Name of ' + label.name" />
                  <select name="editColor" [(ngModel)]="editColor" [attr.aria-label]="'Colour of ' + label.name">
                    @for (c of colors; track c.color) { <option [value]="c.color">{{ c.name }}</option> }
                  </select>
                  <button type="submit" class="small" [disabled]="!editName.trim()">Save</button>
                  <button type="button" class="link" (click)="stopEditing(label.id)">Cancel</button>
                </form>
              } @else {
                <span class="label-line">
                  <span [class]="'label-chip label-' + label.color.toLowerCase()" [title]="label.name">{{ label.name }}</span>
                  <span class="muted small nowrap">on {{ taskCountText(label.taskCount) }}</span>
                </span>
                <span class="label-actions">
                  <button type="button" class="link" [id]="'label-edit-' + label.id" (click)="edit(label)"
                    [attr.aria-label]="'Edit ' + label.name">Edit</button>
                  <button type="button" class="link" (click)="remove(label)" [attr.aria-label]="'Delete ' + label.name">Delete</button>
                </span>
              }
            </li>
          }
        </ul>
      } @else {
        <p class="muted">No labels yet.</p>
      }
    </section>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LabelsCard {
  private readonly api = inject(LabelApi);
  private readonly org = inject(OrgContext);
  private readonly announcer = inject(Announcer);
  private readonly heading = viewChild.required<ElementRef<HTMLElement>>('heading');

  protected readonly labels = signal<Label[]>([]);
  protected readonly error = signal<string | null>(null);
  protected readonly editing = signal<Label | null>(null);
  protected name = '';
  protected color: LabelColor = 'GREY';
  protected editName = '';
  protected editColor: LabelColor = 'GREY';
  protected readonly colors = LABEL_COLORS;
  protected readonly taskCountText = taskCountText;

  constructor() {
    effect(() => {
      const orgId = this.org.orgId();
      untracked(() => {
        this.labels.set([]);
        this.editing.set(null);
        if (orgId !== null) {
          this.api.list(orgId).subscribe({
            next: (labels) => this.labels.set(labels),
            error: (err: unknown) => this.error.set(messageOf(err)),
          });
        }
      });
    });
  }

  add(): void {
    this.error.set(null);
    this.api.create(this.org.id(), { name: this.name.trim(), color: this.color }).subscribe({
      next: (label) => {
        this.put(label);
        this.announcer.announce(`Added the label ${label.name}.`);
        this.name = '';
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  edit(label: Label): void {
    this.editing.set(label);
    this.editName = label.name;
    this.editColor = label.color;
    this.focus(`label-name-${label.id}`);
  }

  stopEditing(id: number): void {
    this.editing.set(null);
    this.focus(`label-edit-${id}`);
  }

  save(label: Label): void {
    this.error.set(null);
    this.api.update(this.org.id(), label.id, { name: this.editName.trim(), color: this.editColor }).subscribe({
      next: (saved) => {
        this.put(saved);
        this.announcer.announce(`Saved the label ${saved.name}.`);
        this.stopEditing(saved.id);
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  /** Reads the list again first: somebody may have put the label on more tasks since the page was opened. */
  remove(label: Label): void {
    const orgId = this.org.id();
    this.error.set(null);
    this.api.list(orgId).subscribe({
      next: (labels) => {
        this.labels.set(labels);
        const current = labels.find((l) => l.id === label.id);
        if (!current || !confirm(deleteQuestion(current))) {
          return;
        }
        this.api.delete(orgId, current.id).subscribe({
          next: () => {
            this.labels.update((all) => all.filter((l) => l.id !== current.id));
            this.announcer.announce(`Deleted the label ${current.name}.`);
            // The button that had the focus is gone with its row.
            this.heading().nativeElement.focus();
          },
          error: (err: unknown) => this.error.set(messageOf(err)),
        });
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  private put(label: Label): void {
    this.labels.update((all) => [...all.filter((l) => l.id !== label.id), label].sort((a, b) => a.name.localeCompare(b.name)));
  }

  /** Once the row is drawn in its other shape. */
  private focus(id: string): void {
    setTimeout(() => document.getElementById(id)?.focus());
  }
}
