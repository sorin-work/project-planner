import { ApiToken } from '../../core/models';
import { formatDate, timeAgo, today } from '../../shared/dates';

const HOUR_MS = 3_600_000;

export function isExpired(token: ApiToken, now: Date): boolean {
  return Date.parse(token.expiresAt) <= now.getTime();
}

/** "Read only · last used 2 hours ago · expires 3 Mar". */
export function tokenLine(token: ApiToken, now: Date): string {
  const until = formatDate(today(new Date(token.expiresAt)), today(now));
  return [
    token.readOnly ? 'Read only' : 'Read and write',
    lastUsed(token, now),
    isExpired(token, now) ? `expired ${until}` : `expires ${until}`,
  ].join(' · ');
}

/** The server notes a use at most once an hour, so within that hour it is not said more exactly. */
function lastUsed(token: ApiToken, now: Date): string {
  if (!token.lastUsedAt) {
    return 'never used';
  }
  return now.getTime() - Date.parse(token.lastUsedAt) < HOUR_MS ? 'used in the last hour' : `last used ${timeAgo(token.lastUsedAt, now)}`;
}
