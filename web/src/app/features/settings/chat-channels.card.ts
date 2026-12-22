import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, inject, signal, untracked, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { Observable } from 'rxjs';
import { ChatApi } from '../../core/chat.api';
import { messageOf } from '../../core/errors';
import { ChatChannel, ChatEvent, ChatKind, ProjectOption } from '../../core/models';
import { OrgContext } from '../../core/org-context.service';
import { ProjectApi } from '../../core/project.api';
import { Announce } from '../../shared/announce';
import { ADDRESS_HINTS, CHAT_EVENTS, CHAT_KINDS, DEFAULT_EVENTS, canHear, hearsText, newAddressResumes, stateText } from './chat-text';

/**
 * The chat channels the organisation posts to, for owners and managers: add one from the
 * address of an incoming webhook, send it a test message, pause, change and remove it. The
 * address is typed in and never shown again, only its end.
 */
@Component({
  selector: 'app-chat-channels-card',
  imports: [FormsModule, Announce],
  template: `
    <section class="card" aria-labelledby="chat-title">
      <h2 id="chat-title">Chat channels</h2>
      <p class="muted small">
        Post what happens to a channel of {{ kindNames() }}. Everybody in the channel reads it, whether they are in this
        organisation or not.
      </p>
      @if (message()) {
        <p class="alert success" role="status" [appAnnounce]="message()">{{ message() }}</p>
      }
      @if (error()) {
        <p class="alert error" role="alert">{{ error() }}</p>
      }
      @if (channels().length) {
        <ul class="chat-list">
          @for (c of channels(); track c.id) {
            <li>
              <p><strong>{{ c.name }}</strong> <span class="muted small">{{ kinds[c.kind] }} · address ending in {{ c.addressEnd }}</span></p>
              <p class="small">{{ hearsText(c) }}</p>
              @if (stateText(c); as state) {
                <p class="small" [class.danger]="state.bad" [class.muted]="!state.bad">{{ state.text }}</p>
              }
              <div class="chat-buttons">
                <button type="button" class="link" [disabled]="busy()" (click)="test(c)" [attr.aria-label]="'Send a test message to ' + c.name">
                  Send a test message</button>
                <button type="button" class="link" [disabled]="busy()" (click)="toggle(c)" [attr.aria-label]="(c.active ? 'Pause ' : 'Resume ') + c.name">
                  {{ c.active ? 'Pause' : 'Resume' }}</button>
                <button type="button" class="link" [disabled]="busy()" (click)="edit(c)" [attr.aria-label]="'Change ' + c.name">Change</button>
                <button type="button" class="link" [disabled]="busy()" (click)="remove(c)" [attr.aria-label]="'Remove ' + c.name">Remove</button>
              </div>
            </li>
          }
        </ul>
      } @else if (loaded()) {
        <p class="muted">No channels yet.</p>
      }
      <h3>{{ editing() ? 'Change ' + editing()!.name : 'Add a channel' }}</h3>
      <form class="form-grid" (ngSubmit)="save()">
        <div class="field"><label for="chat-kind">Chat</label>
          <select id="chat-kind" name="kind" [ngModel]="kind()" (ngModelChange)="kind.set($event)" [disabled]="!!editing()">
            @for (k of offered(); track k) { <option [value]="k">{{ kinds[k] }}</option> }
          </select></div>
        <div class="field"><label for="chat-name">Name</label>
          <input #nameInput id="chat-name" name="name" [ngModel]="name()" (ngModelChange)="name.set($event)" maxlength="80" placeholder="#website" required /></div>
        <div class="field span-2"><label for="chat-address">Webhook address</label>
          <input id="chat-address" name="address" [ngModel]="address()" (ngModelChange)="address.set($event)" maxlength="500" autocomplete="off"
            spellcheck="false" aria-describedby="chat-address-hint" [required]="!editing()" />
          <p class="muted small" id="chat-address-hint">
            @if (editing(); as c) {
              Leave empty to keep the one ending in {{ c.addressEnd }}.
            } @else {
              {{ hints[kind()] }}
            }
            Whoever has it can post to the channel, so it is stored encrypted and not shown again.
          </p></div>
        <div class="field span-2"><label for="chat-project">Project</label>
          <select id="chat-project" name="project" [ngModel]="projectId()" (ngModelChange)="projectId.set($event)">
            <option [ngValue]="null">All projects</option>
            @for (p of projects(); track p.id) { <option [ngValue]="p.id">{{ p.code }} {{ p.name }}</option> }
          </select></div>
        <fieldset class="span-2 chat-events">
          <legend>Post when</legend>
          @for (e of events; track e.event) {
            <label class="checkbox"><input type="checkbox" [name]="e.event" [checked]="ticked(e.event)" [disabled]="!canHear(e.event, projectId())"
              [attr.aria-describedby]="describedBy(e.event)" (change)="tick(e.event, $any($event.target).checked)" /> {{ e.label }}</label>
          }
          @if (ticked('MONEY_BUDGET')) {
            <p class="alert info" id="chat-money-note">Everybody in the channel will see the amount spent and the budget, members and guests too.</p>
          }
          @if (projectId() !== null) {
            <p class="muted small" id="chat-week-note">A submitted week belongs to no project, so only a channel for all projects hears about it.</p>
          }
        </fieldset>
        <div class="actions span-2">
          @if (editing()) {
            <button type="button" (click)="cancel()">Cancel</button>
          }
          <button type="submit" class="primary" [disabled]="!ready()">{{ editing() ? 'Save channel' : 'Add channel' }}</button>
        </div>
      </form>
    </section>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ChatChannelsCard {
  private readonly api = inject(ChatApi);
  private readonly projectApi = inject(ProjectApi);
  private readonly org = inject(OrgContext);
  private readonly nameInput = viewChild<ElementRef<HTMLInputElement>>('nameInput');

  protected readonly channels = signal<ChatChannel[]>([]);
  protected readonly offered = signal<ChatKind[]>(['SLACK', 'DISCORD']);
  protected readonly projects = signal<ProjectOption[]>([]);
  protected readonly loaded = signal(false);
  protected readonly busy = signal(false);
  protected readonly message = signal<string | null>(null);
  protected readonly error = signal<string | null>(null);

  protected readonly editing = signal<ChatChannel | null>(null);
  protected readonly kind = signal<ChatKind>('SLACK');
  protected readonly name = signal('');
  protected readonly address = signal('');
  protected readonly projectId = signal<number | null>(null);
  private readonly chosen = signal<ReadonlySet<ChatEvent>>(new Set(DEFAULT_EVENTS));

  protected readonly kinds = CHAT_KINDS;
  protected readonly hints = ADDRESS_HINTS;
  protected readonly events = CHAT_EVENTS;
  protected readonly canHear = canHear;
  protected readonly hearsText = hearsText;
  protected readonly stateText = stateText;

  protected readonly kindNames = computed(() => {
    const names = this.offered().map((k) => CHAT_KINDS[k]);
    return names.length > 1 ? `${names.slice(0, -1).join(', ')} or ${names[names.length - 1]}` : names.join('');
  });
  /** What is ticked and can be heard about, in the order of the boxes. */
  private readonly wanted = computed(() => CHAT_EVENTS.map((e) => e.event).filter((e) => this.ticked(e)));
  protected readonly ready = computed(
    () => !this.busy() && !!this.name().trim() && (!!this.editing() || !!this.address().trim()) && this.wanted().length > 0,
  );

  constructor() {
    effect(() => {
      const orgId = this.org.orgId();
      untracked(() => {
        this.channels.set([]);
        this.projects.set([]);
        this.loaded.set(false);
        this.message.set(null);
        this.error.set(null);
        this.clear();
        if (orgId !== null) {
          this.load(orgId);
        }
      });
    });
  }

  protected ticked(event: ChatEvent): boolean {
    return this.chosen().has(event) && canHear(event, this.projectId());
  }

  protected tick(event: ChatEvent, on: boolean): void {
    const chosen = new Set(this.chosen());
    if (on) {
      chosen.add(event);
    } else {
      chosen.delete(event);
    }
    this.chosen.set(chosen);
  }

  protected describedBy(event: ChatEvent): string | null {
    if (event === 'MONEY_BUDGET' && this.ticked(event)) {
      return 'chat-money-note';
    }
    return event === 'TIMESHEET_SUBMITTED' && this.projectId() !== null ? 'chat-week-note' : null;
  }

  protected edit(channel: ChatChannel): void {
    this.editing.set(channel);
    this.kind.set(channel.kind);
    this.name.set(channel.name);
    this.address.set('');
    this.projectId.set(channel.projectId ?? null);
    this.chosen.set(new Set(channel.events));
    this.message.set(null);
    this.error.set(null);
    this.nameInput()?.nativeElement.focus();
  }

  protected cancel(): void {
    this.clear();
    this.error.set(null);
    this.nameInput()?.nativeElement.focus();
  }

  protected save(): void {
    if (!this.ready()) {
      return;
    }
    const channel = this.editing();
    const address = this.address().trim();
    const projectId = this.projectId();
    const common = { name: this.name().trim(), events: this.wanted(), ...(projectId === null ? {} : { projectId }) };
    if (!channel) {
      this.run(this.api.add(this.org.id(), { ...common, kind: this.kind(), address }), (added) => {
        this.channels.update((all) => [...all, added]);
        this.clear();
        this.message.set(`${added.name} was added. Send a test message to see it arrive.`);
      });
      return;
    }
    const change = {
      ...common,
      ...(projectId === null ? { clearProject: true } : {}),
      ...(address ? { address } : {}),
      // Somebody who enters a new address for a channel that lost its old one means it to work again.
      ...(address && newAddressResumes(channel) ? { active: true } : {}),
    };
    this.run(this.api.change(this.org.id(), channel.id, change), (changed) => {
      this.replace(changed);
      this.clear();
      this.message.set(`${changed.name} was saved.`);
    });
  }

  protected toggle(channel: ChatChannel): void {
    this.run(this.api.change(this.org.id(), channel.id, { active: !channel.active }), (changed) => {
      this.replace(changed);
      this.message.set(changed.active ? `${changed.name} is on again.` : `${changed.name} is paused.`);
    });
  }

  protected test(channel: ChatChannel): void {
    this.run(this.api.test(this.org.id(), channel.id), (result) => {
      this.replace(result.channel);
      if (result.delivered) {
        this.message.set(`A test message was sent to ${channel.name}.`);
      } else {
        this.error.set(`${channel.name}: ${stateText(result.channel).text}`);
      }
    });
  }

  protected remove(channel: ChatChannel): void {
    if (!confirm(`Remove ${channel.name}? Nothing is posted to it any more.`)) {
      return;
    }
    this.run(this.api.remove(this.org.id(), channel.id), () => {
      this.channels.update((all) => all.filter((c) => c.id !== channel.id));
      if (this.editing()?.id === channel.id) {
        this.clear();
      }
      this.message.set(`${channel.name} was removed.`);
    });
  }

  /** One request at a time. An answer for an organisation that is no longer the selected one is not shown. */
  private run<T>(request: Observable<T>, done: (value: T) => void): void {
    const orgId = this.org.orgId();
    this.message.set(null);
    this.error.set(null);
    this.busy.set(true);
    request.subscribe({
      next: (value) => {
        this.busy.set(false);
        if (this.org.orgId() === orgId) {
          done(value);
        }
      },
      error: (err: unknown) => {
        this.busy.set(false);
        if (this.org.orgId() === orgId) {
          this.error.set(messageOf(err));
        }
      },
    });
  }

  private replace(channel: ChatChannel): void {
    this.channels.update((all) => all.map((c) => (c.id === channel.id ? channel : c)));
  }

  private clear(): void {
    this.editing.set(null);
    this.kind.set(this.offered()[0] ?? 'SLACK');
    this.name.set('');
    this.address.set('');
    this.projectId.set(null);
    this.chosen.set(new Set(DEFAULT_EVENTS));
  }

  private load(orgId: number): void {
    const current = () => this.org.orgId() === orgId;
    this.api.channels(orgId).subscribe({
      next: (answer) => {
        if (current()) {
          this.channels.set(answer.channels);
          this.offered.set(answer.kinds);
          this.loaded.set(true);
        }
      },
      error: (err: unknown) => {
        if (current()) {
          this.error.set(messageOf(err));
        }
      },
    });
    this.projectApi.options(orgId).subscribe({
      next: (list) => {
        if (current()) {
          this.projects.set(list);
        }
      },
      // Without the list a channel can still be added for all projects.
      error: () => undefined,
    });
  }
}
