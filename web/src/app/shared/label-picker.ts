import { ChangeDetectionStrategy, Component, ElementRef, inject, input, output, viewChild } from '@angular/core';
import { TaskLabel } from '../core/models';

/**
 * A button that opens a list of labels to tick. Escape closes it and leaves the focus on the
 * button, and so does a click or a Tab to somewhere else, which keeps the focus it went to.
 */
@Component({
  selector: 'app-label-picker',
  template: `
    <details #details class="label-picker" (toggle)="onToggle()">
      <summary [attr.aria-label]="description() || null">{{ text() }}</summary>
      <fieldset class="label-options card" tabindex="-1">
        <legend class="sr-only">{{ legend() }}</legend>
        @for (label of options(); track label.id) {
          <label>
            <input type="checkbox" [checked]="selected().includes(label.id)" (change)="toggle(label.id)" />
            <span [class]="'label-chip label-' + label.color.toLowerCase()" [title]="label.name">{{ label.name }}</span>
          </label>
        } @empty {
          <p class="muted small">{{ emptyText() }}</p>
        }
      </fieldset>
    </details>
  `,
  host: {
    '(keydown.escape)': 'onEscape($event)',
    '(focusout)': 'onFocusOut($event)',
    '(document:click)': 'onDocumentClick($event)',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LabelPicker {
  readonly options = input.required<TaskLabel[]>();
  readonly selected = input.required<number[]>();
  /** What the button says. */
  readonly text = input.required<string>();
  /** What the button is called for a screen reader, when its text alone is not enough. */
  readonly description = input('');
  readonly legend = input.required<string>();
  readonly emptyText = input('No labels.');

  /** The ticked labels after a change. */
  readonly changed = output<number[]>();
  readonly opened = output();

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly details = viewChild.required<ElementRef<HTMLDetailsElement>>('details');

  toggle(id: number): void {
    const selected = this.selected();
    this.changed.emit(selected.includes(id) ? selected.filter((s) => s !== id) : [...selected, id]);
  }

  onToggle(): void {
    if (this.details().nativeElement.open) {
      this.opened.emit();
    }
  }

  onEscape(event: Event): void {
    const details = this.details().nativeElement;
    if (details.open) {
      // Only the list closes, not the task panel around it.
      event.preventDefault();
      details.open = false;
      details.querySelector('summary')?.focus();
    }
  }

  onFocusOut(event: FocusEvent): void {
    // Without a new target the focus went nowhere, as on a click on a chip in the list.
    if (event.relatedTarget && !this.host.nativeElement.contains(event.relatedTarget as Node)) {
      this.details().nativeElement.open = false;
    }
  }

  onDocumentClick(event: Event): void {
    if (!this.host.nativeElement.contains(event.target as Node)) {
      this.details().nativeElement.open = false;
    }
  }
}
