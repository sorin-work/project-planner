import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { AuthService } from '../../core/auth.service';
import { ChatChannel } from '../../core/models';
import { ChatChannelsCard } from './chat-channels.card';

const PATH = '/api/orgs/7/chat-channels';
const SITE: ChatChannel = { id: 1, kind: 'SLACK', name: '#site', addressEnd: 'x7Qa', projectId: 3, projectName: 'Website', events: ['TASK_DONE'], active: true };
const GONE: ChatChannel = { id: 2, kind: 'DISCORD', name: 'studio', addressEnd: 'k2Pd', events: ['SCHEDULE'], active: false,
  lastFailureAt: new Date().toISOString(), lastFailure: 'REMOVED' };

describe('ChatChannelsCard', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<ChatChannelsCard>;
  let el: HTMLElement;

  beforeEach(async () => {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(AuthService).me.set({
      user: { id: 5, email: 'maya@example.com', name: 'Maya Collins', handle: 'maya' },
      organisations: [{ organisationId: 7, organisationName: 'Brightline Studio', role: 'MANAGER', currency: 'EUR' }],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ChatChannelsCard);
    fixture.detectChanges();
    http.expectOne(PATH).flush({ kinds: ['SLACK', 'DISCORD'], channels: [SITE, GONE] });
    http.expectOne('/api/orgs/7/projects/options').flush([{ id: 3, code: 'WEB', name: 'Website', status: 'ACTIVE' }]);
    await fixture.whenStable();
    el = fixture.nativeElement as HTMLElement;
  });

  afterEach(() => {
    vi.restoreAllMocks();
    http.verify();
  });

  const button = (name: string) => [...el.querySelectorAll('button')].find((b) => (b.getAttribute('aria-label') ?? b.textContent!.trim()) === name)!;
  const box = (event: string) => el.querySelector<HTMLInputElement>(`input[name="${event}"]`)!;

  async function type(id: string, value: string): Promise<void> {
    const input = el.querySelector<HTMLInputElement>(`#${id}`)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  async function pickProject(index: number): Promise<void> {
    const select = el.querySelector<HTMLSelectElement>('#chat-project')!;
    select.selectedIndex = index;
    select.dispatchEvent(new Event('change'));
    await fixture.whenStable();
  }

  it('lists the channels with what they hear and what is wrong', () => {
    expect(el.textContent).toContain('address ending in x7Qa');
    expect(el.textContent).toContain('Website: tasks done');
    expect(el.textContent).toContain('Switched off');
    expect([...el.querySelectorAll('#chat-kind option')].map((o) => o.textContent)).toEqual(['Slack', 'Discord']);
  });

  it('adds a channel without the amounts, and says who sees them when they are ticked', async () => {
    expect(button('Add channel').disabled).toBe(true);
    await type('chat-name', '#all');
    await type('chat-address', ' https://hooks.slack.com/services/T/B/x ');
    expect(box('MONEY_BUDGET').checked).toBe(false);
    expect(el.querySelector('#chat-money-note')).toBeNull();
    box('MONEY_BUDGET').click();
    await fixture.whenStable();
    expect(el.querySelector('#chat-money-note')!.textContent).toContain('Everybody in the channel will see the amount');
    box('MONEY_BUDGET').click();
    await fixture.whenStable();

    button('Add channel').click();
    const add = http.expectOne(PATH);
    expect(add.request.body).toEqual({ kind: 'SLACK', name: '#all', address: 'https://hooks.slack.com/services/T/B/x',
      events: ['TASK_DONE', 'MILESTONE_REACHED', 'SCHEDULE', 'HOURS_BUDGET', 'TIMESHEET_SUBMITTED'] });
    add.flush({ ...SITE, id: 9, name: '#all', projectId: undefined, projectName: undefined });
    await fixture.whenStable();
    expect(el.querySelector('[role="status"]')!.textContent).toContain('#all was added');
    expect(el.querySelector<HTMLInputElement>('#chat-address')!.value).toBe('');
  });

  it('does not offer submitted weeks to a channel for one project', async () => {
    await type('chat-name', '#web');
    await type('chat-address', 'https://hooks.slack.com/services/T/B/x');
    await pickProject(1);
    expect(box('TIMESHEET_SUBMITTED').disabled).toBe(true);
    expect(box('TIMESHEET_SUBMITTED').checked).toBe(false);
    button('Add channel').click();
    const add = http.expectOne(PATH);
    expect(add.request.body.projectId).toBe(3);
    expect(add.request.body.events).not.toContain('TIMESHEET_SUBMITTED');
    add.flush({ status: 400, code: 'invalid_chat_address', message: 'A Slack address looks like this' }, { status: 400, statusText: 'Bad Request' });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('A Slack address looks like this');
    expect(el.querySelector<HTMLInputElement>('#chat-name')!.value).toBe('#web');
  });

  it('changes a channel without sending an address that was not typed', async () => {
    button('Change #site').click();
    await fixture.whenStable();
    expect(el.querySelector<HTMLSelectElement>('#chat-kind')!.disabled).toBe(true);
    expect(el.querySelector<HTMLInputElement>('#chat-address')!.value).toBe('');
    await pickProject(0);
    button('Save channel').click();
    const change = http.expectOne(`${PATH}/1`);
    expect(change.request.method).toBe('PATCH');
    expect(change.request.body).toEqual({ name: '#site', events: ['TASK_DONE'], clearProject: true });
    change.flush({ ...SITE, projectId: undefined, projectName: undefined });
    await fixture.whenStable();
    expect(el.textContent).toContain('All projects: tasks done');
    expect(button('Add channel')).toBeTruthy();
  });

  it('switches a channel on again with a new address', async () => {
    button('Change studio').click();
    await fixture.whenStable();
    await type('chat-address', 'https://discord.com/api/webhooks/1/x');
    button('Save channel').click();
    const change = http.expectOne(`${PATH}/2`);
    expect(change.request.body).toEqual({ name: 'studio', events: ['SCHEDULE'], clearProject: true, address: 'https://discord.com/api/webhooks/1/x', active: true });
    change.flush({ ...GONE, active: true, lastFailure: undefined });
    await fixture.whenStable();
    expect(el.textContent).not.toContain('Switched off');
  });

  it('sends a test message and says when it did not arrive', async () => {
    button('Send a test message to #site').click();
    await fixture.whenStable();
    expect(button('Pause #site').disabled).toBe(true);
    http.expectOne(`${PATH}/1/test`).flush({ delivered: true, channel: { ...SITE, lastSuccessAt: new Date().toISOString() } });
    await fixture.whenStable();
    expect(el.querySelector('[role="status"]')!.textContent).toContain('A test message was sent to #site');
    expect(el.textContent).toContain('Last message just now');

    button('Send a test message to #site').click();
    http.expectOne(`${PATH}/1/test`).flush({ delivered: false, channel: { ...SITE, active: false, lastFailureAt: new Date().toISOString(), lastFailure: 'REMOVED' } });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('the webhook no longer exists');
    expect(button('Resume #site')).toBeTruthy();
  });

  it('pauses, and removes after asking', async () => {
    button('Pause #site').click();
    const pause = http.expectOne(`${PATH}/1`);
    expect(pause.request.body).toEqual({ active: false });
    pause.flush({ ...SITE, active: false });
    await fixture.whenStable();
    expect(el.textContent).toContain('Paused.');

    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false);
    button('Remove #site').click();
    ask.mockReturnValue(true);
    button('Remove #site').click();
    http.expectOne(`${PATH}/1`).flush(null);
    await fixture.whenStable();
    expect(el.textContent).not.toContain('address ending in x7Qa');
  });
});
