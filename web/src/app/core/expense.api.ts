import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { Expense, ExpenseInput } from './models';

/** The expenses of a project: a member's own, everybody's for owners and managers. */
@Injectable({ providedIn: 'root' })
export class ExpenseApi {
  private readonly http = inject(HttpClient);

  list(projectId: number): Observable<Expense[]> {
    return this.http.get<Expense[]>(`/api/projects/${projectId}/expenses`);
  }

  add(projectId: number, input: ExpenseInput): Observable<Expense> {
    return this.http.post<Expense>(`/api/projects/${projectId}/expenses`, input);
  }

  change(projectId: number, id: number, input: ExpenseInput): Observable<Expense> {
    return this.http.put<Expense>(`/api/projects/${projectId}/expenses/${id}`, input);
  }

  delete(projectId: number, id: number): Observable<void> {
    return this.http.delete<void>(`/api/projects/${projectId}/expenses/${id}`);
  }

  /** The expenses of a range as CSV, as a blob so the auth header can be sent. Without a project, of all of them. */
  csv(orgId: number, from: string, to: string, projectId: number | null): Observable<Blob> {
    let params = new HttpParams().set('from', from).set('to', to);
    if (projectId !== null) {
      params = params.set('projectId', projectId);
    }
    return this.http.get(`/api/orgs/${orgId}/expenses.csv`, { params, responseType: 'blob' });
  }
}
