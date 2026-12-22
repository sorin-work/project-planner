import { ChangeDetectionStrategy, Component, ElementRef, Injector, afterNextRender, inject, input, signal, viewChild } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { map } from 'rxjs';
import { FormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth.service';
import { challengeOf, messageOf } from '../../core/errors';
import { CodeStep } from './code-step';

@Component({
  selector: 'app-login-page',
  imports: [CodeStep, ReactiveFormsModule, RouterLink],
  template: `
    <main class="auth-page">
      @if (challenge(); as c) {
        <app-code-step [challenge]="c" (signedIn)="enter()" (expired)="again($event)" (cancelled)="again(null)" />
      } @else {
        <form class="card auth-card" [formGroup]="form" (ngSubmit)="submit()" novalidate>
          <h1 class="brand">project-planner</h1>
          <p class="muted">Plan projects, track time and keep delivery on budget.</p>

          <label for="email">Email</label>
          <input id="email" type="email" formControlName="email" autocomplete="username" />
          @if (form.controls.email.touched && form.controls.email.invalid) {
            <p class="field-error">Enter a valid email address</p>
          }

          <label for="password">Password</label>
          <input #password id="password" type="password" formControlName="password" autocomplete="current-password" />
          @if (form.controls.password.touched && form.controls.password.invalid) {
            <p class="field-error">Enter your password</p>
          }

          @if (reset() === 'done') {
            <p class="alert success" role="status">Your password was changed. Sign in with the new one.</p>
          }
          @if (error()) {
            <p class="alert error" role="alert">{{ error() }}</p>
          }
          <button class="primary wide" type="submit" [disabled]="busy()">{{ busy() ? 'Signing in…' : 'Sign in' }}</button>
          @if (mail()) {
            <p class="muted small"><a routerLink="/forgot">Forgot your password?</a></p>
          }
          <p class="muted small">No account yet? <a routerLink="/signup">Create one</a></p>
          <p class="muted small demo-hint">Demo: demo&#64;example.com / demo-password</p>
        </form>
      }
    </main>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  readonly returnUrl = input<string>();
  /** Set by the reset page after a new password was saved. */
  readonly reset = input<string>();

  /** The link to reset a password only shows when the server sends mail. */
  protected readonly mail = toSignal(this.auth.options$.pipe(map((options) => options.mail)), { initialValue: false });

  protected readonly form = inject(FormBuilder).nonNullable.group({
    email: ['', [Validators.required, Validators.email]],
    password: ['', Validators.required],
  });
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  /** Set once the password was right and a code has to follow. */
  protected readonly challenge = signal<string | null>(null);
  private readonly password = viewChild<ElementRef<HTMLInputElement>>('password');
  private readonly injector = inject(Injector);

  submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    const { email, password } = this.form.getRawValue();
    this.auth.login(email, password).subscribe({
      next: () => this.enter(),
      error: (err: unknown) => {
        const challenge = challengeOf(err);
        if (challenge) {
          this.form.controls.password.reset();
          this.challenge.set(challenge);
        } else {
          this.error.set(messageOf(err));
        }
        this.busy.set(false);
      },
    });
  }

  enter(): void {
    void this.router.navigateByUrl(this.returnUrl() || '/');
  }

  /** Back to the password, with the email still there. */
  again(why: string | null): void {
    this.challenge.set(null);
    this.error.set(why);
    afterNextRender(() => this.password()?.nativeElement.focus(), { injector: this.injector });
  }
}
