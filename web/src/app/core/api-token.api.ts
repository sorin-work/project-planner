import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ApiToken, CreatedApiToken } from './models';

/** Your personal API tokens: `/api/me/tokens`. */
@Injectable({ providedIn: 'root' })
export class ApiTokenApi {
  private readonly http = inject(HttpClient);

  list(): Observable<ApiToken[]> {
    return this.http.get<ApiToken[]>('/api/me/tokens');
  }

  create(body: { name: string; readOnly: boolean; expiresInDays: number }): Observable<CreatedApiToken> {
    return this.http.post<CreatedApiToken>('/api/me/tokens', body);
  }

  revoke(id: number): Observable<void> {
    return this.http.delete<void>(`/api/me/tokens/${id}`);
  }
}
