import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  Attachment, AttachmentLink, BulkTaskChange, ChecklistItem, Comment, Dependency, DependencyType, ImportResult, ImportRow, Priority, Task,
  TaskChange, TaskStatus,
} from './models';

export interface NewTask {
  title: string;
  description?: string | null;
  phaseId?: number | null;
  parentId?: number | null;
  status?: TaskStatus;
  priority?: Priority;
  estimateHours?: number | null;
  startDate?: string | null;
  dueDate?: string | null;
  assigneeId?: number | null;
  milestone?: boolean;
  labelIds?: number[];
}

export interface ImportBody {
  rows: ImportRow[];
  /** Only say what would be made and what is wrong. */
  dryRun: boolean;
  leaveUnknownUnassigned: boolean;
}

export interface TaskPatch {
  title?: string;
  description?: string;
  phaseId?: number;
  clearPhase?: boolean;
  status?: TaskStatus;
  priority?: Priority;
  estimateHours?: number;
  startDate?: string;
  dueDate?: string;
  clearDates?: boolean;
  assigneeId?: number;
  clearAssignee?: boolean;
  milestone?: boolean;
  position?: number;
  /** All the labels the task has from now on. Left out, they stay as they are. */
  labelIds?: number[];
}

/** One change to several tasks. The API takes exactly one of the fields. */
export interface TaskBulkEdit {
  status?: TaskStatus;
  assigneeId?: number;
  clearAssignee?: true;
  priority?: Priority;
  phaseId?: number;
  clearPhase?: true;
  /** Working days, negative for earlier. */
  shiftDays?: number;
  delete?: true;
}

@Injectable({ providedIn: 'root' })
export class TaskApi {
  private readonly http = inject(HttpClient);

  list(projectId: number): Observable<Task[]> {
    return this.http.get<Task[]>(`/api/projects/${projectId}/tasks`);
  }

  get(id: number): Observable<Task> {
    return this.http.get<Task>(`/api/tasks/${id}`);
  }

  create(projectId: number, body: NewTask): Observable<Task> {
    return this.http.post<Task>(`/api/projects/${projectId}/tasks`, body);
  }

  /** Makes all of the rows into tasks, or none of them when one has a mistake. */
  importRows(projectId: number, body: ImportBody): Observable<ImportResult> {
    return this.http.post<ImportResult>(`/api/projects/${projectId}/tasks/import`, body);
  }

  update(id: number, patch: TaskPatch): Observable<TaskChange> {
    return this.http.patch<TaskChange>(`/api/tasks/${id}`, patch);
  }

  /** Changes up to two hundred tasks of a project at once: all of them or none. */
  bulk(projectId: number, taskIds: number[], edit: TaskBulkEdit): Observable<BulkTaskChange> {
    return this.http.post<BulkTaskChange>(`/api/projects/${projectId}/tasks/bulk`, { taskIds, ...edit });
  }

  shift(id: number, days: number): Observable<TaskChange> {
    return this.http.post<TaskChange>(`/api/tasks/${id}/shift`, { days });
  }

  delete(id: number): Observable<void> {
    return this.http.delete<void>(`/api/tasks/${id}`);
  }

  dependencies(projectId: number): Observable<Dependency[]> {
    return this.http.get<Dependency[]>(`/api/projects/${projectId}/dependencies`);
  }

  addDependency(successorId: number, predecessorId: number, lagDays = 0, type: DependencyType = 'FS'): Observable<TaskChange> {
    return this.http.post<TaskChange>(`/api/tasks/${successorId}/dependencies`, { predecessorId, lagDays, type });
  }

  /** Changes the type or the lag of a link. Its successor may be pushed later, never earlier. */
  updateDependency(id: number, change: { type?: DependencyType; lagDays?: number }): Observable<TaskChange> {
    return this.http.patch<TaskChange>(`/api/dependencies/${id}`, change);
  }

  removeDependency(id: number): Observable<void> {
    return this.http.delete<void>(`/api/dependencies/${id}`);
  }

  attachments(taskId: number): Observable<Attachment[]> {
    return this.http.get<Attachment[]>(`/api/tasks/${taskId}/attachments`);
  }

  /** Sends one file as the form field "file". The browser sets the multipart boundary. */
  uploadAttachment(taskId: number, file: File): Observable<Attachment> {
    const form = new FormData();
    form.append('file', file, file.name);
    return this.http.post<Attachment>(`/api/tasks/${taskId}/attachments`, form);
  }

  /** A link that works for two minutes. With {@code preview} an image is shown in the page instead of downloaded. */
  attachmentLink(id: number, preview = false): Observable<AttachmentLink> {
    return this.http.post<AttachmentLink>(`/api/attachments/${id}/link`, null, { params: { preview } });
  }

  deleteAttachment(id: number): Observable<void> {
    return this.http.delete<void>(`/api/attachments/${id}`);
  }

  checklist(taskId: number): Observable<ChecklistItem[]> {
    return this.http.get<ChecklistItem[]>(`/api/tasks/${taskId}/checklist`);
  }

  /** Adds items at the end. The answer has the new ones only. */
  addChecklistItems(taskId: number, texts: string[]): Observable<ChecklistItem[]> {
    return this.http.post<ChecklistItem[]>(`/api/tasks/${taskId}/checklist`, { items: texts.map((text) => ({ text })) });
  }

  updateChecklistItem(id: number, change: { text?: string; done?: boolean }): Observable<ChecklistItem> {
    return this.http.patch<ChecklistItem>(`/api/checklist-items/${id}`, change);
  }

  /** Moves an item to a place counted from 0. The answer is the whole list. */
  moveChecklistItem(id: number, position: number): Observable<ChecklistItem[]> {
    return this.http.post<ChecklistItem[]>(`/api/checklist-items/${id}/move`, { position });
  }

  deleteChecklistItem(id: number): Observable<void> {
    return this.http.delete<void>(`/api/checklist-items/${id}`);
  }

  comments(taskId: number): Observable<Comment[]> {
    return this.http.get<Comment[]>(`/api/tasks/${taskId}/comments`);
  }

  addComment(taskId: number, body: string): Observable<Comment> {
    return this.http.post<Comment>(`/api/tasks/${taskId}/comments`, { body });
  }

  editComment(id: number, body: string): Observable<Comment> {
    return this.http.put<Comment>(`/api/comments/${id}`, { body });
  }

  deleteComment(id: number): Observable<void> {
    return this.http.delete<void>(`/api/comments/${id}`);
  }
}
