import type { ApiTokenAccessScope } from './apiTokens';
import { API_BASE_URL, ApiError, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

// Issue #3440: the signed-in half of RFC 8628 device authorization. A native
// client starts a flow and shows its user a short code; the user enters it on
// the web approval screen (/device), sees which device is asking, and approves
// (with re-authentication) or denies it. The native client then receives one
// ordinary API token, listed and revocable under Settings > Account > API tokens.

export interface DeviceAuthPending {
  name: string;
  client_id: string;
  /** The API-token scopes the device asked for; approving grants exactly these. */
  scopes: ApiTokenAccessScope[];
  created_at: string;
  expires_at: string;
}

export interface DeviceAuthDecisionInput {
  user_code: string;
  decision: 'approve' | 'deny';
  current_password?: string;
  code?: string;
  assertion?: Record<string, unknown>;
}

export interface DeviceAuthDecisionResponse {
  status: 'approved' | 'denied';
  name: string;
}

/** Look up which device is asking behind a user code. Read-only. */
export async function verifyDeviceAuth(userCode: string): Promise<DeviceAuthPending> {
  const response = await apiFetch(`${API_BASE_URL}/device-auth/verify`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify({ user_code: userCode }),
  });
  if (!response.ok) throw await deviceAuthError(response);
  return (await response.json()) as DeviceAuthPending;
}

/** Approve or deny the flow. Empty re-authentication fields are not sent. */
export async function decideDeviceAuth(
  input: DeviceAuthDecisionInput,
): Promise<DeviceAuthDecisionResponse> {
  const body: DeviceAuthDecisionInput = { user_code: input.user_code, decision: input.decision };
  if (input.current_password) body.current_password = input.current_password;
  if (input.assertion) body.assertion = input.assertion;
  else if (input.code) body.code = input.code;
  const response = await apiFetch(`${API_BASE_URL}/device-auth/approve`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(body),
  });
  if (!response.ok) throw await deviceAuthError(response);
  return (await response.json()) as DeviceAuthDecisionResponse;
}

// The error to throw for a failed call, carrying the reason code so the page
// shows translated text. Wrong codes and failed re-authentication lock with a
// 429 whose body is still the flat lockout shape (top-level reason_code and
// retry_after, deprecated for v2.0.0, issue #2108); everything else is the
// standard envelope.
async function deviceAuthError(response: Response): Promise<ApiError> {
  if (response.status !== 429) return parseErrorResponse(response);
  let flat: Record<string, unknown> = {};
  try {
    flat = (await response.json()) as Record<string, unknown>;
  } catch {
    // fall through to the generic lockout error
  }
  const params = { ...((flat.reason_params as Record<string, string | number> | undefined) ?? {}) };
  if (params.retry_after === undefined && typeof flat.retry_after === 'number') {
    params.retry_after = flat.retry_after;
  }
  return new ApiError(
    typeof flat.message === 'string' ? flat.message : 'Too many attempts. Please try again later.',
    'ACCOUNT_LOCKED',
    429,
    undefined,
    undefined,
    typeof flat.reason_code === 'string' ? flat.reason_code : undefined,
    params,
  );
}
