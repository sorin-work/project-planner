import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { LabelColor, TaskLabel } from '../core/models';

/**
 * The colours a label can have, with their names. Each has a `.label-…` rule in the
 * stylesheet, whose contrast is measured in both themes (contrast.spec.ts).
 */
export const LABEL_COLORS: { color: LabelColor; name: string }[] = [
  { color: 'GREY', name: 'Grey' },
  { color: 'RED', name: 'Red' },
  { color: 'ORANGE', name: 'Orange' },
  { color: 'GREEN', name: 'Green' },
  { color: 'TEAL', name: 'Teal' },
  { color: 'BLUE', name: 'Blue' },
  { color: 'PURPLE', name: 'Purple' },
  { color: 'PINK', name: 'Pink' },
];

/**
 * Labels as chips, each with its name: the colour is never the only thing that tells two
 * apart. With `max`, the ones that do not fit are counted in a last chip that names them.
 */
@Component({
  selector: 'app-label-chips',
  template: `
    @if (labels().length) {
      <ul class="label-chips" aria-label="Labels">
        @for (label of shown(); track label.id) {
          <li [class]="'label-chip label-' + label.color.toLowerCase()" [title]="label.name">{{ label.name }}</li>
        }
        @if (rest(); as more) {
          <li class="label-chip label-more" [title]="more.names">
            <span aria-hidden="true">+{{ more.count }}</span><span class="sr-only">and {{ more.names }}</span>
          </li>
        }
      </ul>
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LabelChips {
  readonly labels = input.required<TaskLabel[]>();
  /** How many chips to show at most, the one that counts the others not included. */
  readonly max = input(Infinity);

  protected readonly shown = computed(() => this.labels().slice(0, this.max()));
  protected readonly rest = computed(() => {
    const hidden = this.labels().slice(this.max());
    return hidden.length ? { count: hidden.length, names: hidden.map((l) => l.name).join(', ') } : null;
  });
}
