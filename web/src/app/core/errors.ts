import { HttpErrorResponse } from '@angular/common/http';
import { ApiError } from './models';

/** A message that can be shown to the user for any failed request. */
export function messageOf(error: unknown): string {
  if (error instanceof HttpErrorResponse) {
    const body = error.error as Partial<ApiError> | null;
    if (body && typeof body === 'object' && body.message) {
      if (body.errors?.length) {
        return body.errors.map((e) => `${e.field} ${e.message}`).join(', ');
      }
      return body.message;
    }
    if (error.status === 0) {
      return 'Cannot reach the server. Check your connection and try again.';
    }
    return `Request failed (${error.status})`;
  }
  if (error instanceof Error) {
    return error.message;
  }
  return 'Something went wrong';
}

/** The stable code of a failed request, null when the server did not answer with one. */
export function codeOf(error: unknown): string | null {
  return bodyOf(error)?.code ?? null;
}

/** What a right password is answered with when a code has to follow, null for any other error. */
export function challengeOf(error: unknown): string | null {
  return codeOf(error) === 'two_factor_required' ? (bodyOf(error)?.challenge ?? null) : null;
}

function bodyOf(error: unknown): Partial<ApiError> | null {
  return error instanceof HttpErrorResponse ? (error.error as Partial<ApiError> | null) : null;
}

/** Field-level validation messages keyed by field name. */
export function fieldErrors(error: unknown): Record<string, string> {
  const result: Record<string, string> = {};
  if (error instanceof HttpErrorResponse) {
    const body = error.error as Partial<ApiError> | null;
    for (const e of body?.errors ?? []) {
      result[e.field] = e.message;
    }
  }
  return result;
}
