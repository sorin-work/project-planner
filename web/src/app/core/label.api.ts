import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { Label, LabelColor } from './models';

export interface LabelInput {
  name: string;
  color: LabelColor;
}

/** The labels of an organisation: `/api/orgs/{id}/labels`. Which task has which goes with the task (`TaskApi`). */
@Injectable({ providedIn: 'root' })
export class LabelApi {
  private readonly http = inject(HttpClient);

  list(orgId: number): Observable<Label[]> {
    return this.http.get<Label[]>(`/api/orgs/${orgId}/labels`);
  }

  create(orgId: number, body: LabelInput): Observable<Label> {
    return this.http.post<Label>(`/api/orgs/${orgId}/labels`, body);
  }

  update(orgId: number, id: number, body: LabelInput): Observable<Label> {
    return this.http.put<Label>(`/api/orgs/${orgId}/labels/${id}`, body);
  }

  delete(orgId: number, id: number): Observable<void> {
    return this.http.delete<void>(`/api/orgs/${orgId}/labels/${id}`);
  }
}
