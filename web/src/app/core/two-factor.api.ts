import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, tap } from 'rxjs';
import { AuthService } from './auth.service';
import { TwoFactorOn, TwoFactorSetup, TwoFactorState } from './models';

/** Your own two-factor sign-in. The second step of signing in itself is in {@link AuthService}. */
@Injectable({ providedIn: 'root' })
export class TwoFactorApi {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);

  state(): Observable<TwoFactorState> {
    return this.http.get<TwoFactorState>('/api/me/two-factor');
  }

  setUp(password: string): Observable<TwoFactorSetup> {
    return this.http.post<TwoFactorSetup>('/api/me/two-factor/setup', { password });
  }

  /** Every other session ends. The answer carries the token this one goes on with. */
  enable(password: string, code: string): Observable<TwoFactorOn> {
    return this.http
      .post<TwoFactorOn>('/api/me/two-factor/enable', { password, code })
      .pipe(tap((on) => this.auth.store(on.session)));
  }

  disable(password: string, code: string): Observable<void> {
    return this.http.post<void>('/api/me/two-factor/disable', { password, code });
  }

  newRecoveryCodes(password: string, code: string): Observable<{ recoveryCodes: string[] }> {
    return this.http.post<{ recoveryCodes: string[] }>('/api/me/two-factor/recovery-codes', { password, code });
  }
}
