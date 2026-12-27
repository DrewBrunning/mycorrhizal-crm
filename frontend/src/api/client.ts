// API client with authentication and error handling
// Uses httpOnly cookies for authentication (credentials: 'include')
import { API_BASE_URL } from '../auth';
import i18n from '../i18n/config';
import { localizeReason } from '../i18n/reason';
import { UserFacingError } from '../utils/userFacingError';
import { type FieldReasonResponse, parseErrorBody } from './errorBody';
import { notifySessionExpired } from './sessionExpiry';

export { API_BASE_URL };

// Default request timeout in milliseconds (30 seconds). `?.` (not just `||`)
// because this module is also loaded directly by Node in the Playwright
// harness (e2e/global-setup.ts imports contacts.ts), where import.meta.env is
// undefined -- Vite always injects it, Node never does. The optional chain
// also prevents Vite from statically inlining the env value at build time
// (the property lookup survives as runtime code), which is a deliberate
// trade-off for cross-runtime compatibility.
const DEFAULT_TIMEOUT = parseInt(import.meta.env?.VITE_REQUEST_TIMEOUT || '30000', 10);

// Backend error response structure
export interface BackendErrorResponse {
  error: {
    code: string;
    message: string;
    details?: Record<string, string>;
    // ADR 0038: optional, flat string/number params for the reason's template.
    reason_code?: string;
    reason_params?: Record<string, string | number>;
    // Issue #2105: one reason per field on a VALIDATION_ERROR, alongside the
    // legacy field -> English message `details` map.
    field_reasons?: Record<string, FieldReasonResponse>;
  };
  request_id?: string;
  timestamp?: string;
}

export type { FieldReasonResponse } from './errorBody';

// Custom API error class with detailed information
export class ApiError extends Error {
  code: string;
  status: number;
  details?: Record<string, string>;
  requestId?: string;
  reasonCode?: string;
  reasonParams?: Record<string, string | number>;
  fieldReasons?: Record<string, FieldReasonResponse>;

  constructor(
    message: string,
    code: string = 'UNKNOWN_ERROR',
    status: number = 500,
    details?: Record<string, string>,
    requestId?: string,
    reasonCode?: string,
    reasonParams?: Record<string, string | number>,
    fieldReasons?: Record<string, FieldReasonResponse>,
  ) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.details = details;
    this.requestId = requestId;
    this.reasonCode = reasonCode;
    this.reasonParams = reasonParams;
    this.fieldReasons = fieldReasons;
  }

  // The translated message for reasonCode, or undefined when the client cannot
  // render it (unknown code, or a param the template needs is missing) so the
  // caller falls back to the server's English (ADR 0038). Never returns a
  // template with an unfilled {{placeholder}}.
  private localizedReason(): string | undefined {
    return localizeReason(this.reasonCode, this.reasonParams);
  }

  // The translated per-field messages for a VALIDATION_ERROR, or undefined when
  // any entry cannot be rendered (unknown code, or a missing param) so the
  // caller can fall back to the English `details` map (issue #2105).
  private localizedFieldReasons(): string[] | undefined {
    const fieldReasons = this.fieldReasons;
    if (!fieldReasons) return undefined;
    const entries = Object.values(fieldReasons);
    if (entries.length === 0) return undefined;
    const messages: string[] = [];
    for (const entry of entries) {
      const translated = localizeReason(entry.reason_code, entry.reason_params);
      if (translated === undefined) return undefined;
      messages.push(translated);
    }
    return messages;
  }

  // Get a user-friendly error message including field details.
  //
  // `details` carries two different things depending on the error code, and
  // conflating them was a real bug: this method used to join the detail
  // VALUES for every error that had any.
  //
  //   - VALIDATION_ERROR: details maps a field name to a human-readable
  //     message ({name: "Name is required"}), so joining the values is
  //     exactly right.
  //   - INVALID_INPUT: apperrors.ErrInvalidInput(field, reason) sends
  //     {field, reason} (sometimes plus a raw-input key such as `id`), NOT a
  //     field -> message map. Only `reason` is prose; joining the values
  //     leaked the raw field name ("credentials. Meerkat rejected ..."). With
  //     no reason the server-built message ("Invalid value for field 'x'")
  //     is shown instead.
  //   - everything else: details carries machine context, not prose.
  //     `ErrNotFound("Contact").WithDetails("id", id)` — 77 call sites do
  //     this — meant a missing contact rendered to the user as a bare
  //     "99999999" instead of "Contact not found".
  //
  // Server-fault errors (5xx) additionally append the request id. Every
  // backend error response and every backend log line carries that id, so it
  // is the only thing that lets a user's "it broke" be located in the logs —
  // but it was previously only ever console.error'd, which no user reads. A
  // 4xx is the user's own input and needs no correlation id.
  getDisplayMessage(): string {
    let message = this.message;
    if (this.code === 'VALIDATION_ERROR') {
      // Per-field reasons (or the legacy English details) describe the actual
      // problems; the top-level validation_request_failed reason is only a
      // generic summary (issue #4101).
      const localizedFields = this.localizedFieldReasons();
      if (localizedFields !== undefined) {
        message = localizedFields.join('. ');
      } else if (this.details && Object.keys(this.details).length > 0) {
        message = Object.values(this.details)
          .map((msg) => `${msg}`)
          .join('. ');
      } else {
        const localized = this.localizedReason();
        if (localized !== undefined) {
          message = localized;
        }
      }
    } else {
      const localized = this.localizedReason();
      if (localized !== undefined) {
        message = localized;
      } else if (this.code === 'INVALID_INPUT') {
        const reason = this.details?.reason;
        if (typeof reason === 'string' && reason !== '') {
          message = reason;
        }
      }
    }

    if (this.status >= 500 && this.requestId) {
      return `${message} ${i18n.t('errors.requestRef', { id: this.requestId })}`;
    }
    return message;
  }
}

// ADR 0008: the backend's answer (412, PRECONDITION_FAILED) to a write whose
// `If-Match` revision is stale. Per ADR 0010 there is no automatic merge, so
// callers surface a conflict prompt instead of retrying.
export function isPreconditionFailed(err: unknown): err is ApiError {
  return err instanceof ApiError && (err.status === 412 || err.code === 'PRECONDITION_FAILED');
}

// Formats a revision as the quoted entity-tag the backend's checkIfMatch accepts.
export function ifMatchHeader(revision: number): Record<string, string> {
  return { 'If-Match': `"${revision}"` };
}

// getAuthHeaders plus, when `revision` is known, the `If-Match` precondition.
// Omitted, the write is unconditional (last-writer-wins).
export function getConditionalHeaders(revision?: number): HeadersInit {
  return {
    ...getAuthHeaders(),
    ...(revision === undefined ? {} : ifMatchHeader(revision)),
  };
}

// Parse error response from backend
export async function parseErrorResponse(response: Response): Promise<ApiError> {
  try {
    const data: unknown = await response.json();
    const parsed = parseErrorBody(data);
    if (parsed?.hasError) {
      return new ApiError(
        parsed.message ?? parsed.errorText ?? '',
        parsed.code ?? 'UNKNOWN_ERROR',
        response.status,
        parsed.details,
        parsed.requestId,
        parsed.reasonCode,
        parsed.reasonParams,
        parsed.fieldReasons,
      );
    }
  } catch {
    // JSON parsing failed, fall back to status text
  }

  return new ApiError(response.statusText || 'An error occurred', 'UNKNOWN_ERROR', response.status);
}

// Centralized fetch wrapper that handles session expiration and timeouts
export async function apiFetch(
  url: string,
  options: RequestInit = {},
  timeout: number = DEFAULT_TIMEOUT,
): Promise<Response> {
  // Create AbortController for timeout
  const controller = new AbortController();
  const timeoutId = setTimeout(() => controller.abort(), timeout);

  try {
    const response = await fetch(url, {
      ...options,
      credentials: 'include', // Send httpOnly auth cookie
      signal: controller.signal,
    });

    clearTimeout(timeoutId);

    // Issue #557: a 401 used to be a hard `window.location.href = '/login'`
    // from inside this shared wrapper -- unconditional, on any request,
    // including a background poll fired while the user was mid-edit
    // elsewhere. That tore down the whole React tree (and every unsaved
    // field in it) with no prompt. It no longer touches navigation or
    // localStorage at all: it publishes an event (see sessionExpiry.ts) that
    // <SessionExpiredGate> turns into an in-app re-authentication prompt, and
    // throws so the caller's own catch block still runs -- every dialog in
    // this app already leaves its form state untouched in the catch branch
    // of its save handler, so the user's input survives by construction, not
    // by any extra plumbing here.
    //
    // GET/HEAD is a read -- a background poll, a dashboard refresh, an
    // autocomplete lookup -- and does not need to interrupt whatever the user
    // is doing right now. Every mutation in this app is a direct, synchronous
    // user action (Save, Delete, Confirm...), so a 401 there is surfaced
    // immediately.
    if (response.status === 401) {
      const method = (options.method || 'GET').toUpperCase();
      const isMutating = method !== 'GET' && method !== 'HEAD';
      notifySessionExpired(isMutating ? 'blocking' : 'passive');
      throw new ApiError(
        'Session expired. Please sign in again to continue.',
        'SESSION_EXPIRED',
        401,
      );
    }

    return response;
  } catch (error) {
    clearTimeout(timeoutId);

    // Handle timeout error
    if (error instanceof Error && error.name === 'AbortError') {
      throw new UserFacingError(i18n.t('common.requestTimeout', { seconds: timeout / 1000 }));
    }

    throw error;
  }
}

// Helper to create request headers (no longer includes Authorization - using cookies)
export function getAuthHeaders(): HeadersInit {
  return {
    'Content-Type': 'application/json',
  };
}
