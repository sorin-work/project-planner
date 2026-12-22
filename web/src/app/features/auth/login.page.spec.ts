import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { expectNoAxeViolations } from '../../../testing/axe';
import { LoginPage } from './login.page';

describe('LoginPage', () => {
  beforeEach(() => {
    localStorage.clear();
    TestBed.configureTestingModule({
      imports: [LoginPage],
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
  });

  async function render(mail = false) {
    const fixture = TestBed.createComponent(LoginPage);
    fixture.detectChanges();
    TestBed.inject(HttpTestingController).expectOne('/api/auth/options').flush({ mail, inviteLinkRequired: false });
    await fixture.whenStable();
    return { fixture, el: fixture.nativeElement as HTMLElement };
  }

  function type(el: HTMLElement, selector: string, value: string): void {
    const input = el.querySelector<HTMLInputElement>(selector)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
  }

  it('shows validation messages instead of sending an empty form', async () => {
    const { fixture, el } = await render();
    el.querySelector('form')!.dispatchEvent(new Event('submit'));
    await fixture.whenStable();
    expect(el.textContent).toContain('Enter a valid email address');
    TestBed.inject(HttpTestingController).verify();
  });

  it('signs in and goes to the dashboard', async () => {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    const { fixture, el } = await render();
    type(el, '#email', 'demo@example.com');
    type(el, '#password', 'demo-password');
    el.querySelector('form')!.dispatchEvent(new Event('submit'));
    TestBed.inject(HttpTestingController)
      .expectOne('/api/auth/login')
      .flush({ token: 't', expiresAt: '2999-01-01T00:00:00Z', user: { id: 1, email: 'demo@example.com', name: 'Demo', handle: 'demo' } });
    await fixture.whenStable();
    expect(navigate).toHaveBeenCalledWith('/');
  });

  it('shows the server message for bad credentials', async () => {
    const { fixture, el } = await render();
    type(el, '#email', 'demo@example.com');
    type(el, '#password', 'nope');
    el.querySelector('form')!.dispatchEvent(new Event('submit'));
    TestBed.inject(HttpTestingController)
      .expectOne('/api/auth/login')
      .flush({ status: 401, code: 'invalid_credentials', message: 'Email or password is incorrect' }, { status: 401, statusText: 'Unauthorized' });
    await fixture.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Email or password is incorrect');
  });

  it('says how long to wait after too many wrong passwords, and lets the person try again', async () => {
    const { fixture, el } = await render();
    type(el, '#email', 'demo@example.com');
    type(el, '#password', 'nope');
    el.querySelector('form')!.dispatchEvent(new Event('submit'));
    TestBed.inject(HttpTestingController)
      .expectOne('/api/auth/login')
      .flush(
        { status: 429, code: 'too_many_attempts', message: 'Too many wrong passwords. Try again in 2 minutes.' },
        { status: 429, statusText: 'Too Many Requests', headers: { 'Retry-After': '120' } },
      );
    await fixture.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Try again in 2 minutes.');
    expect(el.querySelector<HTMLButtonElement>('button[type=submit]')!.disabled).toBe(false);
  });

  it('offers the reset link only when the server sends mail', async () => {
    const without = await render(false);
    expect(without.el.querySelector('a[href="/forgot"]')).toBeNull();
    without.fixture.destroy();
  });

  it('shows the reset link when the server sends mail, and says when a new password was set', async () => {
    const { fixture, el } = await render(true);
    fixture.componentRef.setInput('reset', 'done');
    await fixture.whenStable();
    expect(el.querySelector('a[href="/forgot"]')?.textContent).toContain('Forgot your password?');
    expect(el.querySelector('[role=status]')?.textContent).toContain('Your password was changed');
  });

  describe('with two-factor sign-in', () => {
    const REQUIRED = { status: 401, code: 'two_factor_required', message: 'Enter the code from your authenticator app', challenge: 'the-challenge' };
    const refused = { status: 401, statusText: 'Unauthorized' };

    async function secondStep() {
      const { fixture, el } = await render();
      document.body.appendChild(el);
      type(el, '#email', 'demo@example.com');
      type(el, '#password', 'demo-password');
      const http = TestBed.inject(HttpTestingController);
      const submit = async () => {
        el.querySelector('form')!.dispatchEvent(new Event('submit'));
        await fixture.whenStable();
      };
      await submit();
      http.expectOne('/api/auth/login').flush(REQUIRED, refused);
      await fixture.whenStable();
      return { fixture, el, http, submit };
    }

    afterEach(() => document.querySelectorAll('body > div').forEach((div) => div.remove()));

    it('asks for the code and signs in with it', async () => {
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
      const { fixture, el, http, submit } = await secondStep();
      fixture.componentRef.setInput('returnUrl', '/time');
      const code = el.querySelector<HTMLInputElement>('#code')!;
      expect(code.autocomplete).toBe('one-time-code');
      expect(code.inputMode ?? code.getAttribute('inputmode')).toBe('numeric');
      expect(document.activeElement).toBe(code);
      expect(el.querySelector('#password')).toBeNull();
      expect(localStorage.getItem('pp.token')).toBeNull();
      await expectNoAxeViolations(el);

      type(el, '#code', '12345');
      await submit();
      expect(el.querySelector('[role=alert]')?.textContent).toContain('six digits');

      type(el, '#code', '123 456');
      await submit();
      const request = http.expectOne('/api/auth/two-factor');
      expect(request.request.body).toEqual({ challenge: 'the-challenge', code: '123 456' });
      request.flush({ token: 't', expiresAt: '2999-01-01T00:00:00Z', user: { id: 1, email: 'demo@example.com', name: 'Demo', handle: 'demo' } });
      await fixture.whenStable();
      expect(navigate).toHaveBeenCalledWith('/time');
      expect(localStorage.getItem('pp.token')).toBe('t');
    });

    it('says when a code was wrong and stays, and takes a recovery code', async () => {
      const { fixture, el, http, submit } = await secondStep();
      type(el, '#code', '000000');
      await submit();
      http.expectOne('/api/auth/two-factor').flush({ status: 401, code: 'invalid_code', message: 'That code is not right, or was used already' }, refused);
      await fixture.whenStable();
      expect(el.querySelector('[role=alert]')?.textContent).toContain('That code is not right');
      expect(document.activeElement?.id).toBe('code');

      [...el.querySelectorAll('button')].find((b) => b.textContent!.includes('recovery code'))!.click();
      await fixture.whenStable();
      const field = el.querySelector<HTMLInputElement>('#code')!;
      expect(field.value).toBe('');
      expect(field.autocomplete).toBe('off');
      expect(field.hasAttribute('inputmode')).toBe(false);
      expect(document.activeElement).toBe(field);
      expect(el.querySelector('[role=alert]')).toBeNull();
      await expectNoAxeViolations(el);
      type(el, '#code', 'aaaa-bbbb-cccc-dddd');
      await submit();
      expect(http.expectOne('/api/auth/two-factor').request.body).toEqual({ challenge: 'the-challenge', code: 'aaaa-bbbb-cccc-dddd' });
    });

    it('goes back to the password when it took too long, and keeps the email', async () => {
      const { fixture, el, http, submit } = await secondStep();
      type(el, '#code', '123456');
      await submit();
      http.expectOne('/api/auth/two-factor').flush(
        { status: 401, code: 'challenge_expired', message: 'That took too long. Enter your password again.' }, refused);
      await fixture.whenStable();
      expect(el.querySelector('#code')).toBeNull();
      expect(el.querySelector('[role=alert]')?.textContent).toContain('That took too long');
      expect(el.querySelector<HTMLInputElement>('#email')!.value).toBe('demo@example.com');
      expect(el.querySelector<HTMLInputElement>('#password')!.value).toBe('');
      expect(document.activeElement?.id).toBe('password');
      expect(el.querySelector<HTMLButtonElement>('button[type=submit]')!.disabled).toBe(false);
    });
  });
});
