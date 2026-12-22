import { ChangeDetectionStrategy, Component, ElementRef, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiTokenApi } from '../../core/api-token.api';
import { AuthService } from '../../core/auth.service';
import { messageOf } from '../../core/errors';
import { ApiToken } from '../../core/models';
import { Announce } from '../../shared/announce';
import { isExpired, tokenLine } from './api-token-text';

/**
 * Your personal API tokens. A new one is shown a single time, in a field to copy it from: it
 * is only kept in this component, so leaving the page or closing the box is the end of it.
 */
@Component({
  selector: 'app-api-tokens-card',
  imports: [FormsModule, Announce],
  template: `
    <section class="card" aria-labelledby="tokens-title">
      <h2 id="tokens-title">API tokens</h2>
      <p class="muted small">
        For a script that works with the API as you, without your password. A token can do what you can do, except change
        your password, change two-factor sign-in or make another token. A new password ends all of them, and so does
        turning on two-factor sign-in.
      </p>
      @if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
      @if (created(); as c) {
        <div class="alert info">
          <label for="t-value">Your new token "{{ c.name }}"</label>
          <div class="copy-row">
            <input #value id="t-value" class="token-value" readonly [value]="c.token" aria-describedby="t-once" (focus)="value.select()" />
            <button type="button" (click)="copy(c.token)">Copy</button>
          </div>
          <p id="t-once" class="small">Copy it now. It is not shown again.</p>
          <div class="actions"><button type="button" (click)="created.set(null)">Done</button></div>
        </div>
      }
      <p class="small" role="status" [appAnnounce]="message()">{{ message() }}</p>
      <form class="form-grid" (ngSubmit)="create()">
        <div class="field span-2"><label for="t-name">What it is for</label>
          <input id="t-name" name="tokenName" [(ngModel)]="name" maxlength="100" autocomplete="off" required /></div>
        <div class="field"><label for="t-access">Access</label>
          <select id="t-access" name="access" [(ngModel)]="readOnly">
            <option [ngValue]="true">Read only</option>
            <option [ngValue]="false">Read and write</option>
          </select></div>
        <div class="field"><label for="t-days">Works for</label>
          <select id="t-days" name="days" [(ngModel)]="days">
            <option [ngValue]="30">30 days</option>
            <option [ngValue]="90">90 days</option>
            <option [ngValue]="365">A year</option>
          </select></div>
        <div class="actions span-2"><button type="submit" class="primary" [disabled]="busy() || !name.trim()">Create token</button></div>
      </form>
      @if (tokens().length) {
        <ul class="calendar-list">
          @for (t of tokens(); track t.id) {
            <li>
              <span>{{ t.name }} <span class="code">…{{ t.lastFour }}</span><br />
                <span class="small" [class]="isExpired(t, now()) ? 'danger' : 'muted'">{{ tokenLine(t, now()) }}</span></span>
              <button type="button" class="link danger" (click)="revoke(t)" [attr.aria-label]="'Revoke ' + t.name">Revoke</button>
            </li>
          }
        </ul>
      } @else if (loaded()) {
        <p class="muted">No API tokens.</p>
      }
    </section>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ApiTokensCard {
  private readonly api = inject(ApiTokenApi);
  private readonly auth = inject(AuthService);
  private readonly value = viewChild<ElementRef<HTMLInputElement>>('value');

  protected readonly tokens = signal<ApiToken[]>([]);
  protected readonly loaded = signal(false);
  protected readonly created = signal<{ name: string; token: string } | null>(null);
  protected readonly message = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly busy = signal(false);
  /** When the list was read: what "expired" and "2 hours ago" are counted from. */
  protected readonly now = signal(new Date());
  protected name = '';
  protected readOnly = true;
  protected days = 30;
  protected readonly isExpired = isExpired;
  protected readonly tokenLine = tokenLine;

  constructor() {
    // A changed password brings a new login token and ends every API token, so ask again then.
    effect(() => {
      const signedIn = this.auth.token() !== null;
      untracked(() => {
        this.created.set(null);
        if (signedIn) {
          this.load();
        }
      });
    });
    // The new token gets the focus, so that it is read out and the next key copies it.
    effect(() => this.value()?.nativeElement.focus());
  }

  create(): void {
    this.message.set(null);
    this.error.set(null);
    this.busy.set(true);
    this.api.create({ name: this.name.trim(), readOnly: this.readOnly, expiresInDays: this.days }).subscribe({
      next: ({ token, details }) => {
        this.busy.set(false);
        this.now.set(new Date());
        this.created.set({ name: details.name, token });
        this.tokens.update((all) => [details, ...all]);
        this.name = '';
      },
      error: (err: unknown) => {
        this.busy.set(false);
        this.error.set(messageOf(err));
      },
    });
  }

  async copy(token: string): Promise<void> {
    this.message.set(null);
    try {
      await navigator.clipboard.writeText(token);
      this.message.set('Token copied.');
    } catch {
      // No clipboard for a page served over plain HTTP, or the browser refused it.
      this.value()?.nativeElement.focus();
      this.message.set('The browser did not allow copying. The token is selected: copy it with the keyboard.');
    }
  }

  revoke(token: ApiToken): void {
    if (!confirm(`Revoke the token "${token.name}"? Whatever uses it stops working at once.`)) {
      return;
    }
    this.message.set(null);
    this.error.set(null);
    this.api.revoke(token.id).subscribe({
      next: () => {
        this.tokens.update((all) => all.filter((t) => t.id !== token.id));
        this.created.set(null);
        this.message.set(`Token "${token.name}" revoked.`);
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }

  private load(): void {
    this.api.list().subscribe({
      next: (tokens) => {
        this.now.set(new Date());
        this.tokens.set(tokens);
        this.loaded.set(true);
      },
      error: (err: unknown) => this.error.set(messageOf(err)),
    });
  }
}
