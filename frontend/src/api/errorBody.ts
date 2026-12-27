// Shared parsing of a backend error response body (ADR 0038). The standard
// shape is the error envelope (`error` is an object), but the deprecated
// account-lockout 429 body is flat: its fields sit at the top level and
// `error` is a string. Both shapes are understood here so every consumer
// resolves the same reason code, parameters and message.

export const ACCOUNT_LOCKED_REASON = 'auth_account_locked';

type ReasonParams = Record<string, string | number>;

export interface FieldReasonResponse {
  reason_code: string;
  reason_params?: ReasonParams;
}

export interface ParsedErrorBody {
  /** The body carries an error object or a string `error` field. */
  hasError: boolean;
  /** The server's `message`, trimmed; absent when blank. */
  message?: string;
  /** The flat string `error` field, trimmed; absent when blank. */
  errorText?: string;
  code?: string;
  details?: Record<string, string>;
  requestId?: string;
  reasonCode?: string;
  reasonParams?: ReasonParams;
  fieldReasons?: Record<string, FieldReasonResponse>;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function nonEmptyString(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : undefined;
}

function asReasonParams(value: unknown): ReasonParams | undefined {
  if (!isRecord(value)) return undefined;
  const params: ReasonParams = {};
  for (const [key, raw] of Object.entries(value)) {
    if (typeof raw === 'string' || typeof raw === 'number') {
      params[key] = raw;
    }
  }
  return params;
}

function asFieldReasons(value: unknown): Record<string, FieldReasonResponse> | undefined {
  return isRecord(value) ? (value as Record<string, FieldReasonResponse>) : undefined;
}

export function parseErrorBody(data: unknown): ParsedErrorBody | undefined {
  if (!isRecord(data)) return undefined;

  const nestedError = isRecord(data.error) ? data.error : undefined;
  const errorString = typeof data.error === 'string' ? data.error : undefined;
  const fields = nestedError ?? data;

  const reasonCode = nonEmptyString(data.reason_code) ?? nonEmptyString(nestedError?.reason_code);
  let reasonParams = asReasonParams(data.reason_params ?? nestedError?.reason_params);
  if (reasonCode === ACCOUNT_LOCKED_REASON && reasonParams?.retry_after === undefined) {
    // retry_after at the top level (flat) or under error.details (envelope).
    const detailRetry =
      nestedError && isRecord(nestedError.details) ? nestedError.details.retry_after : undefined;
    const retryAfter = data.retry_after ?? detailRetry;
    if (typeof retryAfter === 'number') {
      reasonParams = { ...reasonParams, retry_after: retryAfter };
    }
  }

  const code =
    nonEmptyString(fields.code) ??
    (reasonCode === ACCOUNT_LOCKED_REASON ? 'ACCOUNT_LOCKED' : undefined);

  const details = isRecord(fields.details) ? (fields.details as Record<string, string>) : undefined;

  return {
    hasError: nestedError !== undefined || errorString !== undefined,
    message: nonEmptyString(data.message) ?? nonEmptyString(nestedError?.message),
    errorText: nonEmptyString(errorString),
    code,
    details,
    requestId: typeof data.request_id === 'string' ? data.request_id : undefined,
    reasonCode,
    reasonParams,
    fieldReasons: asFieldReasons(fields.field_reasons),
  };
}
