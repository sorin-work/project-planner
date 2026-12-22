import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { qrCode, qrPath } from './qr';

/** The light border a scanner needs around the code, in modules. */
const QUIET = 4;

/** A text as a QR code. Dark on white in both themes: many scanners do not read it the other way round. */
@Component({
  selector: 'app-qr-code',
  template: `
    <svg class="qr-code" role="img" [attr.aria-label]="label()" [attr.viewBox]="viewBox()" shape-rendering="crispEdges">
      <rect width="100%" height="100%" fill="#ffffff" />
      <path [attr.d]="path()" fill="#000000" transform="translate(${QUIET} ${QUIET})" />
    </svg>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class QrCode {
  readonly text = input.required<string>();
  readonly label = input.required<string>();

  private readonly modules = computed(() => qrCode(this.text()));
  protected readonly path = computed(() => qrPath(this.modules()));
  protected readonly viewBox = computed(() => `0 0 ${this.modules().length + 2 * QUIET} ${this.modules().length + 2 * QUIET}`);
}
