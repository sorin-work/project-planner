import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, TestRequest, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { expectNoAxeViolations } from '../../../testing/axe';
import { TwoFactorState } from '../../core/models';
import { TwoFactorCard } from './two-factor.card';

const SECRET = 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP';
const CODES = Array.from({ length: 10 }, (_, i) => `aaaa-bbbb-cccc-ddd${'abcdefghij'[i]}`);
const ON: TwoFactorState = { on: true, since: '2026-03-01T09:00:00Z', recoveryCodesLeft: 8 };
const OFF: TwoFactorState = { on: false, recoveryCodesLeft: 0 };

describe('TwoFactorCard', () => {
  let http: HttpTestingController;
  let fixture: ComponentFixture<TwoFactorCard>;
  let el: HTMLElement;

  async function render(state: TwoFactorState): Promise<void> {
    fixture = TestBed.createComponent(TwoFactorCard);
    el = fixture.nativeElement as HTMLElement;
    document.body.appendChild(el);
    fixture.detectChanges();
    await answer('/api/me/two-factor', state);
  }

  async function answer(url: string, body: unknown, status = 200): Promise<TestRequest> {
    const request = http.expectOne(url);
    request.flush(body as object, { status, statusText: 'x' });
    await fixture.whenStable();
    return request;
  }

  async function type(selector: string, value: string): Promise<void> {
    const input = el.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    await fixture.whenStable();
  }

  async function click(label: string): Promise<void> {
    [...el.querySelectorAll('button')].find((b) => b.textContent!.trim() === label)!.click();
    await fixture.whenStable();
  }

  async function submit(): Promise<void> {
    el.querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
  }

  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    http.verify();
    el.remove();
  });

  it('turns it on: password, QR code and key, first code, recovery codes', async () => {
    await render(OFF);
    await expectNoAxeViolations(el);
    await type('#tf-password', 'correct-horse');
    await submit();
    const setup = await answer('/api/me/two-factor/setup', {
      secret: SECRET,
      uri: `otpauth://totp/project-planner:a%40b.c?secret=${SECRET}&issuer=project-planner`,
    });
    expect(setup.request.body).toEqual({ password: 'correct-horse' });
    await vi.waitFor(() => expect(el.querySelector('svg[role="img"]')).not.toBeNull());
    expect(el.querySelector('.setup-key')!.textContent).toBe('JBSW Y3DP EHPK 3PXP JBSW Y3DP EHPK 3PXP');
    expect(document.activeElement?.textContent).toContain('Scan this');
    expect(el.querySelector('#tf-code')!.getAttribute('autocomplete')).toBe('one-time-code');
    expect(el.querySelector('#tf-code')!.getAttribute('inputmode')).toBe('numeric');
    await expectNoAxeViolations(el);

    // A wrong code says so and leaves the same QR code to try again.
    await type('#tf-code', '000000');
    await submit();
    await answer('/api/me/two-factor/enable', { status: 400, code: 'wrong_code', message: 'That code is not right' }, 400);
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('That code is not right');
    expect(el.querySelector('.setup-key')).not.toBeNull();

    await type('#tf-code', '123 456');
    await submit();
    const enable = await answer('/api/me/two-factor/enable', {
      session: { token: 'new-token', expiresAt: '2999-01-01T00:00:00Z', user: { id: 1, email: 'a@b.c', name: 'A', handle: 'a' } },
      recoveryCodes: CODES,
    });
    expect(enable.request.body).toEqual({ password: 'correct-horse', code: '123 456' });
    await answer('/api/me/two-factor', { ...ON, recoveryCodesLeft: 10 });
    expect(localStorage.getItem('pp.token')).toBe('new-token');
    expect([...el.querySelectorAll('.recovery-codes code')].map((c) => c.textContent)).toEqual(CODES);
    expect(document.activeElement?.textContent).toContain('Your recovery codes');
    await expectNoAxeViolations(el);

    await click('I have saved them');
    expect(el.textContent).not.toContain(CODES[0]);
    expect(el.textContent).toContain('10 of your recovery codes are left');
    expect(document.activeElement?.id).toBe('two-factor-title');
  });

  it('forgets the password and the key when setting it up is cancelled', async () => {
    await render(OFF);
    await type('#tf-password', 'correct-horse');
    await submit();
    await answer('/api/me/two-factor/setup', { secret: SECRET, uri: 'otpauth://totp/x' });
    await click('Cancel');
    expect(el.textContent).not.toContain('JBSW');
    expect(el.querySelector<HTMLInputElement>('#tf-password')!.value).toBe('');
  });

  it('turns it off with the password and a code', async () => {
    await render(ON);
    expect(el.textContent).toContain('8 of your recovery codes are left');
    await click('Turn off');
    expect(document.activeElement?.textContent).toContain('Turn it off');
    await expectNoAxeViolations(el);
    await type('#tf-password', 'nope');
    await type('#tf-code', '123456');
    await submit();
    await answer('/api/me/two-factor/disable', { status: 400, code: 'wrong_password', message: 'Your password is incorrect' }, 400);
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('Your password is incorrect');
    await type('#tf-password', 'correct-horse');
    await submit();
    const request = await answer('/api/me/two-factor/disable', null, 204);
    expect(request.request.body).toEqual({ password: 'correct-horse', code: '123456' });
    await answer('/api/me/two-factor', OFF);
    expect(el.querySelector('[role="status"]')!.textContent).toContain('Two-factor sign-in is off');
    expect(el.querySelector('#tf-password')).not.toBeNull();
  });

  it('makes new recovery codes and says when few are left', async () => {
    await render({ ...ON, recoveryCodesLeft: 1 });
    expect(el.textContent!.replace(/\s+/g, ' ')).toContain('1 of your recovery codes is left. Make new ones before they run out.');
    await click('New recovery codes');
    await type('#tf-password', 'correct-horse');
    await type('#tf-code', 'aaaa-bbbb-cccc-dddd');
    await submit();
    await answer('/api/me/two-factor/recovery-codes', { recoveryCodes: CODES });
    await answer('/api/me/two-factor', { ...ON, recoveryCodesLeft: 10 });
    expect(el.querySelectorAll('.recovery-codes li').length).toBe(10);
  });
});
