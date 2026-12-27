import { localizeReason } from '../i18n/reason';
import { UserFacingError } from '../utils/userFacingError';

// Shared error handling utilities for API responses

export type ErrorDetails = Record<string, unknown> | undefined | null;

export function extractDetailMessage(details: ErrorDetails): string | null {
  if (!details || typeof details !== 'object') {
    return null;
  }

  const normalized = details as Record<string, unknown>;

  const reason = normalized.reason;
  if (typeof reason === 'string' && reason.trim().length > 0) {
    return reason.trim();
  }

  const messages: string[] = [];

  Object.values(normalized).forEach((value) => {
    if (typeof value === 'string' && value.trim().length > 0) {
      messages.push(value.trim());
      return;
    }

    if (Array.isArray(value)) {
      value.forEach((item) => {
        if (typeof item === 'string' && item.trim().length > 0) {
          messages.push(item.trim());
        }
      });
    }
  });

  if (messages.length === 0) {
    return null;
  }

  return messages.join(' ');
}

// The translated per-field messages for a VALIDATION_ERROR's field_reasons, or
// null when any entry cannot be rendered so the caller falls back to details
// (issue #4101).
function localizeFieldReasons(raw: unknown): string | null {
  if (!raw || typeof raw !== 'object') return null;
  const entries = Object.values(raw as Record<string, unknown>);
  if (entries.length === 0) return null;
  const messages: string[] = [];
  for (const entry of entries) {
    if (!entry || typeof entry !== 'object') return null;
    const { reason_code: reasonCode, reason_params: reasonParams } = entry as {
      reason_code?: unknown;
      reason_params?: unknown;
    };
    if (typeof reasonCode !== 'string') return null;
    const params =
      reasonParams && typeof reasonParams === 'object'
        ? (reasonParams as Record<string, string | number>)
        : undefined;
    const translated = localizeReason(reasonCode, params);
    if (translated === undefined) return null;
    messages.push(translated);
  }
  return messages.join('. ');
}

export async function handleResponse(
  response: Response,
  fallback: string,
): Promise<Record<string, any>> {
  const raw = await response.text();
  let data: unknown = null;

  if (raw) {
    try {
      data = JSON.parse(raw);
    } catch {
      data = raw;
    }
  }

  if (response.ok) {
    if (!data) {
      return {};
    }

    return typeof data === 'object' ? (data as Record<string, any>) : { message: data };
  }

  let message = fallback;

  if (data && typeof data === 'object') {
    const errorDetail = (data as { error?: Record<string, unknown> | string }).error;
    const lockoutMessage = (data as { message?: unknown }).message;
    if (response.status === 429 && typeof lockoutMessage === 'string' && lockoutMessage.trim()) {
      // The account lockout body is {error: "Account temporarily locked",
      // message: "Too many failed ... Please try again later."} — the message is
      // the one that tells a locked-out user what to do (issue #1352).
      message = lockoutMessage.trim();
    } else if (errorDetail && typeof errorDetail === 'object') {
      const details = (errorDetail as { details?: ErrorDetails }).details;
      const localizedFields = localizeFieldReasons(
        (errorDetail as { field_reasons?: unknown }).field_reasons,
      );
      const specificMessage = localizedFields ?? extractDetailMessage(details);
      if (specificMessage) {
        message = specificMessage;
      } else {
        const detailMessage = (errorDetail as { message?: unknown }).message;
        if (typeof detailMessage === 'string' && detailMessage.trim().length > 0) {
          message = detailMessage.trim();
        }
      }
    } else if (typeof errorDetail === 'string' && errorDetail.trim().length > 0) {
      // Handle simple string error format: {"error": "message"}
      message = errorDetail.trim();
    } else {
      const topLevelMessage = (data as { message?: unknown }).message;
      if (typeof topLevelMessage === 'string' && topLevelMessage.trim().length > 0) {
        message = topLevelMessage.trim();
      }
    }
  } else if (typeof data === 'string' && data.trim().length > 0) {
    message = data.trim();
  }

  // A server message (or the caller's fallback) meant for display (#2920).
  const structured =
    data && typeof data === 'object'
      ? (data as { error?: { code?: unknown; details?: unknown } }).error
      : undefined;
  throw new UserFacingError(message, {
    code: typeof structured?.code === 'string' ? structured.code : undefined,
    details:
      structured?.details && typeof structured.details === 'object'
        ? (structured.details as Record<string, unknown>)
        : undefined,
  });
}
