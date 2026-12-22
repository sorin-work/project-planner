import {
  ChangeDetectionStrategy, Component, DestroyRef, ElementRef, computed, effect, inject, input, signal, untracked, viewChild,
} from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { EMPTY, Observable, Subject, of, throwError } from 'rxjs';
import { catchError, concatMap, tap } from 'rxjs/operators';
import { Announcer } from '../../core/announcer';
import { messageOf } from '../../core/errors';
import { ChecklistItem } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { TaskApi } from '../../core/task.api';
import { timeAgo } from '../../shared/dates';
import { MAX_TEXT, linesOf, moved, progressText, refusal } from './checklist';
import { ProjectStore } from './project.store';

/** The checklist of one task as the API last told it, in its order, and how many changes are on their way. */
interface Known {
  taskId: number;
  items: Map<number, ChecklistItem>;
  /** False until the list was read: until then nothing is known about its counts either. */
  loaded: boolean;
  pending: number;
}

/**
 * The checklist of a task. A tick, a move and a removal show at once and are sent one after
 * the other, each about one item. Once the last answer is in, the list is what the API said,
 * so a change that was refused is taken back by itself, and what somebody else did shows.
 * The counts on the board and in the list go along.
 */
@Component({
  selector: 'app-task-checklist',
  template: `
    @if (canEdit() || items().length || error()) {
      <section class="panel-section" aria-labelledby="tc-title">
        <h3 id="tc-title">Checklist <span class="muted small">{{ progress() }}</span></h3>
        @if (error()) {
          <p class="alert error" role="alert">{{ error() }}</p>
        }
        @if (doneWithOpen(); as open) {
          <p class="muted small">This task is done with {{ open }} {{ open === 1 ? 'item' : 'items' }} still open.</p>
        }
        <ul class="checklist" (dragover)="dragOver($event)" (drop)="drop($event)">
          @for (item of items(); track item.id; let i = $index) {
            <li [class.dragging]="dragged() === item.id" [attr.data-item]="item.id">
              @if (canEdit()) {
                <span class="drag-handle" draggable="true" aria-hidden="true" title="Drag to move"
                  (dragstart)="dragStart($event, item)" (dragend)="dragged.set(null)">⠿</span>
              }
              @if (editing() === item.id) {
                <input #editField class="grow" [attr.maxlength]="maxText" [value]="item.text" [attr.aria-label]="'Text of ' + item.text"
                  (keydown.enter)="$event.preventDefault(); rename(item, editField.value)"
                  (keydown.escape)="$event.preventDefault(); stopEditing(item.id)" (blur)="rename(item, editField.value)" />
              } @else {
                <input type="checkbox" [id]="'check-' + item.id" [checked]="item.done" [disabled]="!canEdit()"
                  (change)="tick(item, $any($event.target).checked)" />
                <span class="grow">
                  <label [for]="'check-' + item.id" [class.done]="item.done">{{ item.text }}</label>
                  @if (item.doneByName) {
                    <span class="muted small" [title]="item.doneAt ? 'Ticked ' + timeAgo(item.doneAt) : ''">{{ item.doneByName }}</span>
                  }
                </span>
                @if (canEdit()) {
                  <span class="item-buttons">
                    <button type="button" class="icon-button" [attr.data-button]="'edit-' + item.id" (click)="edit(item)"
                      [attr.aria-label]="'Change ' + item.text">✎</button>
                    <button type="button" class="icon-button" [attr.data-button]="'up-' + item.id" [attr.aria-disabled]="i === 0"
                      (click)="step(item, -1)" [attr.aria-label]="'Move ' + item.text + ' up'">↑</button>
                    <button type="button" class="icon-button" [attr.data-button]="'down-' + item.id"
                      [attr.aria-disabled]="i === items().length - 1" (click)="step(item, 1)" [attr.aria-label]="'Move ' + item.text + ' down'">↓</button>
                    <button type="button" class="icon-button" [attr.data-button]="'remove-' + item.id" (click)="remove(item)"
                      [attr.aria-label]="'Remove ' + item.text">✕</button>
                  </span>
                }
              }
            </li>
          }
        </ul>
        @if (canEdit() && loaded()) {
          <form class="quick-add" (submit)="$event.preventDefault(); submit()">
            <input #newItem placeholder="Add an item, or paste a list" aria-label="New checklist item" autocomplete="off"
              [attr.maxlength]="maxText" (paste)="paste($event)" />
            <button type="submit" class="small">Add</button>
          </form>
        }
      </section>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaskChecklist {
  private readonly api = inject(TaskApi);
  private readonly store = inject(ProjectStore);
  private readonly org = inject(OrgContext);
  private readonly announcer = inject(Announcer);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  readonly taskId = input.required<number>();

  private readonly newItem = viewChild<ElementRef<HTMLInputElement>>('newItem');
  protected readonly items = signal<ChecklistItem[]>([]);
  protected readonly loaded = signal(false);
  protected readonly error = signal<string | null>(null);
  /** The item whose text is being changed. */
  protected readonly editing = signal<number | null>(null);
  protected readonly dragged = signal<number | null>(null);

  protected readonly canEdit = computed(() => this.org.isTeam());
  private readonly done = computed(() => this.items().filter((i) => i.done).length);
  protected readonly progress = computed(() => progressText(this.done(), this.items().length));
  /** How many items are open on a task that is done. That is allowed, so it is said and nothing more. */
  protected readonly doneWithOpen = computed(() =>
    this.store.byId().get(this.taskId())?.status === 'DONE' ? this.items().length - this.done() : 0,
  );
  protected readonly timeAgo = timeAgo;
  protected readonly maxText = MAX_TEXT;

  /** The list on screen. Null once the panel is closed, while the last answers may still come in. */
  private known: Known | null = null;
  private renaming: number | null = null;
  /**
   * Everything goes through here one at a time, so that two moves, or a tick and its undo, reach
   * the API in the order they were made. It is not cut off when the panel closes: a tick made just
   * before that is still sent.
   */
  private readonly requests = new Subject<Observable<unknown>>();

  constructor() {
    this.requests.pipe(concatMap((request) => request)).subscribe();
    inject(DestroyRef).onDestroy(() => (this.known = null));
    effect(() => {
      const known: Known = { taskId: this.taskId(), items: new Map(), loaded: false, pending: 0 };
      untracked(() => {
        this.known = known;
        this.items.set([]);
        this.loaded.set(false);
        this.error.set(null);
        this.editing.set(null);
        this.dragged.set(null);
        this.load(known);
      });
    });
  }

  /** Enter or the button: the item goes to the end, and the field is ready for the next one. */
  submit(): void {
    const field = this.newItem()?.nativeElement;
    const text = field?.value.trim();
    field?.focus();
    if (field && text && this.add([text])) {
      field.value = '';
    }
  }

  /** Several lines become several items at once. A single line is pasted into the field as usual. */
  paste(event: ClipboardEvent): void {
    const text = event.clipboardData?.getData('text/plain') ?? '';
    if (!/[\r\n]/.test(text.trim())) {
      return;
    }
    event.preventDefault();
    const field = event.target as HTMLInputElement;
    const lines = linesOf(field.value.slice(0, field.selectionStart ?? 0) + text + field.value.slice(field.selectionEnd ?? 0));
    if (lines.length && this.add(lines)) {
      field.value = '';
    }
  }

  tick(item: ChecklistItem, done: boolean): void {
    const known = this.known;
    if (!known) {
      return;
    }
    this.show(this.items().map((i) => (i.id === item.id ? { ...i, done, doneById: undefined, doneByName: undefined, doneAt: undefined } : i)));
    this.send(known, this.api.updateChecklistItem(item.id, { done }), (saved) => known.items.set(saved.id, saved),
      `"${item.text}" was not ${done ? 'ticked' : 'opened again'}`, item.id);
  }

  edit(item: ChecklistItem): void {
    this.editing.set(item.id);
    setTimeout(() => {
      const field = this.editField(item.id);
      field?.focus();
      field?.select();
    });
  }

  /**
   * Enter, or leaving the field. It stays open until the text is saved, so that nothing typed is
   * lost when it is refused. An empty text changes nothing: removing has a button of its own.
   */
  rename(item: ChecklistItem, value: string): void {
    const known = this.known;
    if (!known || this.editing() !== item.id || this.renaming === item.id) {
      return;
    }
    const text = value.trim();
    if (!text || text === item.text) {
      this.stopEditing(item.id);
      return;
    }
    this.renaming = item.id;
    this.send(known, this.api.updateChecklistItem(item.id, { text }), (saved) => {
      known.items.set(saved.id, saved);
      this.renaming = null;
      if (known === this.known) {
        this.show(this.items().map((i) => (i.id === saved.id ? { ...i, text: saved.text } : i)));
        this.stopEditing(item.id);
      }
    }, `"${item.text}" was not changed`, item.id, () => (this.renaming = null));
  }

  /** Closes the field. The focus goes back to the button that opened it, unless it is somewhere else by now. */
  stopEditing(id: number): void {
    if (this.editing() !== id) {
      return;
    }
    const inField = document.activeElement === this.editField(id);
    this.editing.set(null);
    if (inField) {
      this.focusButton('edit', id);
    }
  }

  /** The up and down buttons. They keep the focus, also at the ends, so that pressing again goes on in the same direction. */
  step(item: ChecklistItem, by: 1 | -1): void {
    const place = this.items().findIndex((i) => i.id === item.id) + by;
    if (place < 0 || place >= this.items().length) {
      this.announcer.announce(`${item.text} is already ${by < 0 ? 'first' : 'last'}.`);
      return;
    }
    this.move(item, place);
    // The row is taken out and put back in its new place, which loses the focus.
    this.focusButton(by < 0 ? 'up' : 'down', item.id);
  }

  remove(item: ChecklistItem): void {
    const known = this.known;
    if (!known) {
      return;
    }
    const index = this.items().findIndex((i) => i.id === item.id);
    this.show(this.items().filter((i) => i.id !== item.id));
    // Removed by somebody else already is as good as removed.
    const request = this.api.deleteChecklistItem(item.id).pipe(catchError((err: unknown) => (isGone(err) ? of(undefined) : throwError(() => err))));
    this.send(known, request, () => known.items.delete(item.id), `"${item.text}" was not removed`);
    this.announcer.announce(`Removed ${item.text}.`);
    const next = this.items()[Math.min(index, this.items().length - 1)];
    if (next) {
      this.focusButton('remove', next.id);
    } else {
      this.newItem()?.nativeElement.focus();
    }
  }

  dragStart(event: DragEvent, item: ChecklistItem): void {
    this.dragged.set(item.id);
    event.dataTransfer?.setData('text/plain', item.text);
    if (event.dataTransfer) {
      event.dataTransfer.effectAllowed = 'move';
      const row = (event.target as HTMLElement).closest('li');
      if (row) {
        event.dataTransfer.setDragImage(row, 0, 0);
      }
    }
  }

  dragOver(event: DragEvent): void {
    if (this.dragged() !== null) {
      event.preventDefault();
    }
  }

  drop(event: DragEvent): void {
    const id = this.dragged();
    if (id === null) {
      return;
    }
    event.preventDefault();
    this.dragged.set(null);
    // Below every other row whose middle is above the pointer.
    const place = [...(event.currentTarget as HTMLElement).querySelectorAll<HTMLElement>('li')].filter((row) => {
      const { top, height } = row.getBoundingClientRect();
      return row.dataset['item'] !== String(id) && top + height / 2 < event.clientY;
    }).length;
    const item = this.items().find((i) => i.id === id);
    if (item && this.items().indexOf(item) !== place) {
      this.move(item, place);
    }
  }

  /** Sends new items. False when they do not fit, which is said without asking the API. */
  private add(texts: string[]): boolean {
    const known = this.known;
    const problem = refusal(texts, this.items().length);
    this.error.set(problem);
    if (problem || !known) {
      return false;
    }
    this.send(known, this.api.addChecklistItems(known.taskId, texts), (added) => {
      added.forEach((item) => known.items.set(item.id, item));
      this.announcer.announce(texts.length > 1 ? `Added ${texts.length} items.` : `Added ${texts[0]}.`);
    }, texts.length > 1 ? 'The items were not added' : `"${texts[0]}" was not added`, null, () => {
      // Back into the field, unless something else is being typed there already.
      const field = this.newItem()?.nativeElement;
      if (field && known === this.known && texts.length === 1 && !field.value) {
        field.value = texts[0];
      }
    });
    return true;
  }

  private move(item: ChecklistItem, place: number): void {
    const known = this.known;
    if (!known) {
      return;
    }
    this.show(moved(this.items(), item.id, place));
    this.send(known, this.api.moveChecklistItem(item.id, place), (list) => (known.items = byId(list)), `"${item.text}" was not moved`, item.id);
    this.announcer.announce(`${item.text} moved to place ${place + 1} of ${this.items().length}.`);
  }

  private load(known: Known): void {
    this.send(known, this.api.checklist(known.taskId), (list) => {
      known.items = byId(list);
      known.loaded = true;
      if (known === this.known) {
        this.loaded.set(true);
      }
    }, 'The checklist could not be read');
  }

  /**
   * Puts a request in the line. {@code accept} notes in {@code known} what the API answered. The
   * screen follows when nothing else is on its way, so that an answer never undoes a later change.
   */
  private send<T>(known: Known, request: Observable<T>, accept: (answer: T) => void, problem: string,
                  itemId: number | null = null, refused?: () => void): void {
    known.pending++;
    this.error.set(null);
    this.requests.next(
      request.pipe(
        tap((answer) => {
          accept(answer);
          this.answered(known);
        }),
        catchError((err: unknown) => {
          const gone = itemId !== null && isGone(err);
          if (gone) {
            // Somebody else removed it.
            known.items.delete(itemId);
          }
          const message = `${problem}: ${gone ? 'it is no longer on the list.' : messageOf(err)}`;
          if (known === this.known) {
            this.error.set(message);
          } else {
            // The task is no longer on screen, and neither is its message.
            this.announcer.alert(message);
          }
          refused?.();
          this.answered(known);
          return EMPTY;
        }),
      ),
    );
  }

  private answered(known: Known): void {
    known.pending--;
    if (known.pending > 0 || !known.loaded) {
      return;
    }
    const items = [...known.items.values()];
    if (known === this.known) {
      this.items.set(items);
    }
    // Also for a task that was left in the meantime: its card is still on the board.
    this.store.setChecklistCounts(known.taskId, items.filter((i) => i.done).length, items.length);
  }

  private show(items: ChecklistItem[]): void {
    this.items.set(items);
    this.store.setChecklistCounts(this.taskId(), items.filter((i) => i.done).length, items.length);
  }

  private editField(id: number): HTMLInputElement | null {
    return this.host.nativeElement.querySelector<HTMLInputElement>(`[data-item="${id}"] input:not([type="checkbox"])`);
  }

  private focusButton(what: 'edit' | 'up' | 'down' | 'remove', id: number): void {
    setTimeout(() => this.host.nativeElement.querySelector<HTMLElement>(`[data-button="${what}-${id}"]`)?.focus());
  }
}

function isGone(err: unknown): boolean {
  return err instanceof HttpErrorResponse && err.status === 404;
}

function byId(items: ChecklistItem[]): Map<number, ChecklistItem> {
  return new Map(items.map((item) => [item.id, item]));
}
