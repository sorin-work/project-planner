import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { ChatChannel, ChatChannels, ChatEvent, ChatKind } from './models';

export interface ChatChannelInput {
  kind: ChatKind;
  name: string;
  address: string;
  projectId?: number;
  events: ChatEvent[];
}

/** Only what is sent changes. */
export interface ChatChannelChange {
  name?: string;
  address?: string;
  projectId?: number;
  clearProject?: boolean;
  events?: ChatEvent[];
  active?: boolean;
}

/** The chat channels of an organisation: `/api/orgs/{id}/chat-channels`. */
@Injectable({ providedIn: 'root' })
export class ChatApi {
  private readonly http = inject(HttpClient);

  channels(orgId: number): Observable<ChatChannels> {
    return this.http.get<ChatChannels>(`/api/orgs/${orgId}/chat-channels`);
  }

  add(orgId: number, body: ChatChannelInput): Observable<ChatChannel> {
    return this.http.post<ChatChannel>(`/api/orgs/${orgId}/chat-channels`, body);
  }

  change(orgId: number, id: number, body: ChatChannelChange): Observable<ChatChannel> {
    return this.http.patch<ChatChannel>(`/api/orgs/${orgId}/chat-channels/${id}`, body);
  }

  remove(orgId: number, id: number): Observable<void> {
    return this.http.delete<void>(`/api/orgs/${orgId}/chat-channels/${id}`);
  }

  /** Sends a test message and says whether the chat took it. */
  test(orgId: number, id: number): Observable<{ delivered: boolean; channel: ChatChannel }> {
    return this.http.post<{ delivered: boolean; channel: ChatChannel }>(`/api/orgs/${orgId}/chat-channels/${id}/test`, {});
  }
}
