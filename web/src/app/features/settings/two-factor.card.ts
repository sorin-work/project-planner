import {
  ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, computed, inject, signal, viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { messageOf } from '../../core/errors';
import { TwoFactorSetup, TwoFactorState } from '../../core/models';
import { TwoFactorApi } from '../../core/two-factor.api';
import { Announce } from '../../shared/announce';
import { formatDate } from '../../shared/dates';
import { QrCode } from '../../shared/qr-code';

/**
 * Two-factor sign-in on the Settings page: turning it on in three steps (the password, the QR
 * code with a first code, the recovery codes), making new recovery codes, turning it off.
 */
@Component({
  selector: 'app-two-factor-card',
  imports: [FormsModule, Announce, QrCode],
  template: `
    <section class="card" aria-labelledby="two-factor-title">
      <h2 #title id="two-factor-title" tabindex="-1">Two-factor sign-in</h2>
      @if (message()) {
        <p class="alert success" role="status" [appAnnounce]="message()">{{ message() }}</p>
      }

      @if (codes(); as list) {
        <h3 #step tabindex="-1">Your recovery codes</h3>
        <p>
          Each of these signs you in once when you don't have your phone. Keep them where you keep your passwords, not on
          the phone. They are not shown again.
        </p>
        <ul class="recovery-codes" aria-label="Recovery codes">
          @for (c of list; track c) { <li><code>{{ c }}</code></li> }
        </ul>
        <div class="actions">
          @if (canCopy) {
            <button type="button" (click)="copy(list)">Copy the codes</button>
          }
          <button type="button" class="primary" (click)="done()">I have saved them</button>
        </div>
      } @else if (setup(); as s) {
        <h3 #step tabindex="-1">Scan this with your authenticator app</h3>
        @defer (on immediate) {
          <app-qr-code [text]="s.uri" label="QR code for your authenticator app. The key below says the same." />
        } @placeholder {
          <div class="qr-code"></div>
        } @error {
          <p class="muted">The QR code could not be loaded. Type the key instead.</p>
        }
        <p class="small">Or type this key into the app: <code class="setup-key">{{ key() }}</code></p>
        <form class="form-grid" (ngSubmit)="turnOn()">
          <div class="field span-2"><label for="tf-code">The six digits it shows now</label>
            <input id="tf-code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code" [(ngModel)]="code" /></div>
          @if (error()) { <p class="alert error span-2" role="alert">{{ error() }}</p> }
          <p class="muted small span-2">Everywhere else you are signed in, you will be signed out, and your API tokens stop working.</p>
          <div class="actions span-2">
            <button type="submit" class="primary" [disabled]="busy() || !code().trim()">Turn on</button>
            <button type="button" (click)="back()">Cancel</button>
          </div>
        </form>
      } @else if (state(); as s) {
        @if (!s.on) {
          <p class="muted small">
            Signing in then takes your password and a code from an app on your phone, such as Aegis, 1Password or Google
            Authenticator. A password somebody else found is not enough any more.
          </p>
          <form class="form-grid" (ngSubmit)="start()">
            <div class="field span-2"><label for="tf-password">Your password</label>
              <input id="tf-password" name="password" type="password" autocomplete="current-password" [(ngModel)]="password" /></div>
            @if (error()) { <p class="alert error span-2" role="alert">{{ error() }}</p> }
            <div class="actions span-2">
              <button type="submit" class="primary" [disabled]="busy() || !password()">Set it up</button></div>
          </form>
        } @else {
          <p>On since {{ since() }}. Signing in asks for a code from your app.</p>
          <p [class]="s.recoveryCodesLeft < 3 ? 'alert error' : 'muted small'">
            {{ s.recoveryCodesLeft }} of your recovery codes {{ s.recoveryCodesLeft === 1 ? 'is' : 'are' }} left.
            @if (s.recoveryCodesLeft < 3) { Make new ones before they run out. }
          </p>
          @if (action(); as a) {
            <h3 #step tabindex="-1">{{ a === 'off' ? 'Turn it off' : 'Make new recovery codes' }}</h3>
            <form class="form-grid" (ngSubmit)="confirm(a)">
              @if (a === 'codes') { <p class="muted small span-2">The ones you have now stop working.</p> }
              <div class="field span-2"><label for="tf-password">Your password</label>
                <input id="tf-password" name="password" type="password" autocomplete="current-password" [(ngModel)]="password" /></div>
              <div class="field span-2"><label for="tf-code">A code from your app, or a recovery code</label>
                <input id="tf-code" name="code" type="text" autocomplete="one-time-code" autocapitalize="none" spellcheck="false" [(ngModel)]="code" /></div>
              @if (error()) { <p class="alert error span-2" role="alert">{{ error() }}</p> }
              <div class="actions span-2">
                <button type="submit" [class]="a === 'off' ? 'danger' : 'primary'" [disabled]="busy() || !password() || !code().trim()">
                  {{ a === 'off' ? 'Turn off' : 'Make new codes' }}</button>
                <button type="button" (click)="back()">Cancel</button>
              </div>
            </form>
          } @else {
            <div class="actions">
              <button type="button" (click)="ask('codes')">New recovery codes</button>
              <button type="button" class="danger" (click)="ask('off')">Turn off</button>
            </div>
          }
        }
      } @else if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
    </section>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TwoFactorCard {
  private readonly api = inject(TwoFactorApi);
  private readonly injector = inject(Injector);

  protected readonly state = signal<TwoFactorState | null>(null);
  protected readonly setup = signal<TwoFactorSetup | null>(null);
  protected readonly codes = signal<string[] | null>(null);
  protected readonly action = signal<'off' | 'codes' | null>(null);
  protected readonly message = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal(false);
  protected readonly password = signal('');
  protected readonly code = signal('');
  /** In fours, the way it is easiest to type. */
  protected readonly key = computed(() => this.setup()?.secret.replace(/(.{4})(?=.)/g, '$1 ') ?? '');
  protected readonly since = computed(() => formatDate(this.state()?.since?.slice(0, 10)));
  /** Only there over https or on localhost. */
  protected readonly canCopy = !!globalThis.navigator?.clipboard;
  private readonly title = viewChild.required<ElementRef<HTMLElement>>('title');
  private readonly step = viewChild<ElementRef<HTMLElement>>('step');

  constructor() {
    this.load();
  }

  start(): void {
    this.send(this.api.setUp(this.password()), (setup) => {
      this.setup.set(setup);
      this.focusStep();
    });
  }

  turnOn(): void {
    // The password is kept from the step before: it is asked for again by the server, not by us.
    this.send(this.api.enable(this.password(), this.code().trim()), (on) => {
      this.showCodes(on.recoveryCodes, 'Two-factor sign-in is on. Everywhere else you were signed in, you are signed out, and your API tokens have ended.');
    });
  }

  done(): void {
    this.codes.set(null);
    this.message.set(null);
    this.focusStep();
  }

  ask(action: 'off' | 'codes'): void {
    this.cancel();
    this.message.set(null);
    this.action.set(action);
    this.focusStep();
  }

  confirm(action: 'off' | 'codes'): void {
    if (action === 'codes') {
      this.send(this.api.newRecoveryCodes(this.password(), this.code().trim()), (answer) =>
        this.showCodes(answer.recoveryCodes, 'The recovery codes from before no longer work.'));
    } else {
      this.send(this.api.disable(this.password(), this.code().trim()), () => {
        this.cancel();
        this.message.set('Two-factor sign-in is off. Your password alone signs you in.');
        this.load();
        this.focusStep();
      });
    }
  }

  private cancel(): void {
    this.setup.set(null);
    this.action.set(null);
    this.password.set('');
    this.code.set('');
    this.error.set(null);
  }

  back(): void {
    this.cancel();
    this.focusStep();
  }

  copy(codes: string[]): void {
    this.message.set(null);
    navigator.clipboard.writeText(codes.join('\n')).then(
      () => this.message.set('Copied.'),
      () => this.message.set('Copying was not allowed. Select the codes and copy them yourself.'),
    );
  }

  private showCodes(codes: string[], message: string): void {
    this.cancel();
    this.codes.set(codes);
    this.message.set(message);
    this.load();
    this.focusStep();
  }

  private load(): void {
    this.api.state().subscribe({
      next: (state) => this.state.set(state),
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  private send<T>(request: Observable<T>, then: (answer: T) => void): void {
    if (this.busy()) {
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    this.message.set(null);
    request.subscribe({
      next: (answer) => {
        this.busy.set(false);
        then(answer);
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.error.set(messageOf(err));
      },
    });
  }

  /** What was just clicked is gone: the heading of what took its place gets the focus, or the card's. */
  private focusStep(): void {
    afterNextRender(() => (this.step() ?? this.title()).nativeElement.focus(), { injector: this.injector });
  }
}
