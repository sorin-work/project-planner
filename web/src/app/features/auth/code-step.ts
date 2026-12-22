import {
  ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, input, output, signal, viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AuthService } from '../../core/auth.service';
import { codeOf, messageOf } from '../../core/errors';

/**
 * The second step of signing in, for an account with two-factor sign-in: the code of the
 * authenticator app, or a recovery code. Takes the place of the form with the password on
 * the pages that sign in.
 */
@Component({
  selector: 'app-code-step',
  imports: [FormsModule],
  template: `
    <form class="card auth-card" (ngSubmit)="submit()" novalidate>
      <h1 class="brand">Two-factor sign-in</h1>
      @if (recovery()) {
        <p class="muted" id="code-help">Type one of the recovery codes you saved. Each works once.</p>
        <label for="code">Recovery code</label>
        <input #field id="code" name="recovery" type="text" autocomplete="off" autocapitalize="none" spellcheck="false"
          aria-describedby="code-help" [attr.aria-invalid]="error() ? true : null" [(ngModel)]="code" />
      } @else {
        <p class="muted" id="code-help">Your password is right. Now type the six digits your authenticator app shows.</p>
        <label for="code">Code</label>
        <input #field id="code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code"
          aria-describedby="code-help" [attr.aria-invalid]="error() ? true : null" [(ngModel)]="code" />
      }
      @if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
      <button class="primary wide" type="submit" [disabled]="busy()">{{ busy() ? 'Signing in…' : 'Sign in' }}</button>
      <p class="muted small">
        <button type="button" class="link" (click)="toggle()">
          {{ recovery() ? 'Use the code from your app' : 'No phone at hand? Use a recovery code' }}</button>
      </p>
      <p class="muted small"><button type="button" class="link" (click)="cancelled.emit()">Back</button></p>
    </form>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CodeStep {
  private readonly auth = inject(AuthService);
  private readonly injector = inject(Injector);

  /** What the right password was answered with. */
  readonly challenge = input.required<string>();
  readonly signedIn = output<void>();
  /** The challenge does not work any more: the password is needed again. Says why. */
  readonly expired = output<string>();
  readonly cancelled = output<void>();

  protected readonly recovery = signal(false);
  protected readonly code = signal('');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  private readonly field = viewChild<ElementRef<HTMLInputElement>>('field');

  constructor() {
    this.focusField();
  }

  toggle(): void {
    this.recovery.update((r) => !r);
    this.code.set('');
    this.error.set(null);
    this.focusField();
  }

  submit(): void {
    if (this.busy()) {
      return;
    }
    const code = this.code().trim();
    if (this.recovery() ? !code : !/^\d{6}$/.test(code.replace(/\s/g, ''))) {
      this.fail(this.recovery() ? 'Enter one of your recovery codes' : 'Enter the six digits from your app');
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.auth.finishLogin(this.challenge(), code).subscribe({
      next: () => this.signedIn.emit(),
      error: (err: unknown) => {
        this.busy.set(false);
        if (codeOf(err) === 'challenge_expired') {
          this.expired.emit(messageOf(err));
        } else {
          this.fail(messageOf(err));
        }
      },
    });
  }

  /** Back in the field with the text selected, so that the next code can be typed over it. */
  private fail(message: string): void {
    this.error.set(message);
    this.focusField();
  }

  private focusField(): void {
    afterNextRender(() => {
      this.field()?.nativeElement.focus();
      this.field()?.nativeElement.select();
    }, { injector: this.injector });
  }
}
