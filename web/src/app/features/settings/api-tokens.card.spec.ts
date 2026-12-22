import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ApiToken } from '../../core/models';
import { AuthService } from '../../core/auth.service';
import { expectNoAxeViolations } from '../../../testing/axe';
import { ApiTokensCard } from './api-tokens.card';

const SECRET = 'pp_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-abcde';
const OLD: ApiToken = { id: 1, name: 'Old script', lastFour: 'x7Qk', readOnly: true, createdAt: '2026-01-01T00:00:00Z', expiresAt: '2999-01-01T00:00:00Z' };
const FRESH: ApiToken = { ...OLD, id: 2, name: 'Calendar', lastFour: 'bcde', readOnly: false };

describe('ApiTokensCard', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<ApiTokensCard>;
  let el: HTMLElement;

  beforeEach(async () => {
    localStorage.clear();
    localStorage.setItem('pp.token', 'login');
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(ApiTokensCard);
    el = fixture.nativeElement as HTMLElement;
    document.body.append(el);
    fixture.detectChanges();
    http.expectOne('/api/me/tokens').flush([OLD]);
    await fixture.whenStable();
  });

  afterEach(() => {
    el.remove();
    localStorage.clear();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    http.verify();
  });

  const button = (text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent!.trim() === text)!;
  const field = () => el.querySelector<HTMLInputElement>('#t-value');

  async function create(): Promise<void> {
    const name = el.querySelector<HTMLInputElement>('#t-name')!;
    name.value = ' Calendar ';
    name.dispatchEvent(new Event('input'));
    const access = el.querySelector<HTMLSelectElement>('#t-access')!;
    access.selectedIndex = 1;
    access.dispatchEvent(new Event('change'));
    const days = el.querySelector<HTMLSelectElement>('#t-days')!;
    days.selectedIndex = 2;
    days.dispatchEvent(new Event('change'));
    await fixture.whenStable();
    button('Create token').click();
    const request = http.expectOne('/api/me/tokens');
    expect(request.request.body).toEqual({ name: 'Calendar', readOnly: false, expiresInDays: 365 });
    request.flush({ token: SECRET, details: FRESH });
    await fixture.whenStable();
  }

  it('starts with the careful choice and needs a name', () => {
    expect(el.querySelector<HTMLSelectElement>('#t-access')!.selectedOptions[0].textContent).toBe('Read only');
    expect(el.querySelector<HTMLSelectElement>('#t-days')!.selectedOptions[0].textContent).toBe('30 days');
    expect(button('Create token').disabled).toBe(true);
  });

  it('shows a new token once, with the focus on it', async () => {
    await create();
    expect(field()!.value).toBe(SECRET);
    expect(document.activeElement).toBe(field());
    expect([...el.querySelectorAll('li')].map((li) => li.textContent)).toEqual([
      expect.stringContaining('Calendar'),
      expect.stringContaining('Old script'),
    ]);
    await expectNoAxeViolations(el);

    button('Done').click();
    await fixture.whenStable();
    expect(field()).toBeNull();
    expect(el.innerHTML).not.toContain(SECRET);
  });

  it('copies the token, and selects it when the browser has no clipboard', async () => {
    await create();
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { clipboard: { writeText } });
    button('Copy').click();
    await fixture.whenStable();
    expect(writeText).toHaveBeenCalledWith(SECRET);
    expect(el.querySelector('[role="status"]')!.textContent).toBe('Token copied.');

    vi.stubGlobal('navigator', {});
    button('Copy').click();
    await fixture.whenStable();
    expect(el.querySelector('[role="status"]')!.textContent).toContain('copy it with the keyboard');
    expect(field()!.selectionEnd! - field()!.selectionStart!).toBe(SECRET.length);
  });

  it('asks before it revokes', async () => {
    const ask = vi.spyOn(window, 'confirm').mockReturnValue(false);
    const revoke = el.querySelector<HTMLButtonElement>('button[aria-label="Revoke Old script"]')!;
    revoke.click();
    http.expectNone('/api/me/tokens/1');
    ask.mockReturnValue(true);
    revoke.click();
    http.expectOne('/api/me/tokens/1').flush(null);
    await fixture.whenStable();
    expect(el.querySelector('li')).toBeNull();
    expect(el.textContent).toContain('No API tokens.');
  });

  it('says why a token was refused', async () => {
    const card = fixture.componentInstance as unknown as { name: string; create(): void };
    card.name = 'Script';
    card.create();
    http.expectOne('/api/me/tokens').flush({ status: 400, code: 'validation_failed', message: 'Some fields are invalid' }, { status: 400, statusText: 'Bad Request' });
    await fixture.whenStable();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('Some fields are invalid');
  });

  it('asks for the list again after a new password, which ended the tokens', async () => {
    TestBed.inject(AuthService).changePassword('old', 'new-password').subscribe();
    http.expectOne('/api/me/password').flush({ token: 'next', expiresAt: '2999-01-01T00:00:00Z', user: {} });
    TestBed.tick();
    http.expectOne('/api/me/tokens').flush([]);
    await fixture.whenStable();
    expect(el.textContent).toContain('No API tokens.');
  });
});
