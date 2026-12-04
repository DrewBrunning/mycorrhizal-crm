// User settings and preferences API calls
import { API_BASE_URL, apiFetch, getAuthHeaders } from './client';
import { handleResponse } from './errorHandling';
import type { SecondFactorProof } from './webauthn';

export async function updateLanguage(language: string): Promise<string> {
  const response = await apiFetch(`${API_BASE_URL}/users/language`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ language }),
  });

  const data = await handleResponse(response, 'Unable to update language.');
  return data?.message || 'Language updated successfully.';
}

export async function updateDateFormat(dateFormat: string): Promise<string> {
  const response = await apiFetch(`${API_BASE_URL}/users/date-format`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ date_format: dateFormat }),
  });

  const data = await handleResponse(response, 'Unable to update date format.');
  return data?.message || 'Date format updated successfully.';
}

// Time-format preference (issue #1830): 'auto' | '12h' | '24h'.
export async function updateTimeFormat(timeFormat: string): Promise<string> {
  const response = await apiFetch(`${API_BASE_URL}/users/time-format`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ time_format: timeFormat }),
  });

  const data = await handleResponse(response, 'Unable to update time format.');
  return data?.message || 'Time format updated successfully.';
}

// Issue #2010: allow/disallow account-password authentication on
// CardDAV/CalDAV when no second factor is enrolled.
export async function updateDAVPasswordPolicy(allow: boolean): Promise<boolean> {
  const response = await apiFetch(`${API_BASE_URL}/users/dav-password-policy`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ allow }),
  });

  const data = await handleResponse(response, 'Unable to update DAV password policy.');
  return !!data?.allow_dav_password;
}

// Returns the user's enabled extended contact fields, or null if never configured
// (in which case the caller should apply DEFAULT_ENABLED_CONTACT_FIELDS).
export async function getEnabledContactFields(): Promise<string[] | null> {
  const response = await apiFetch(`${API_BASE_URL}/users/enabled-contact-fields`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });

  const data = await handleResponse(response, 'Unable to get enabled contact fields.');
  return data?.enabled_contact_fields ?? null;
}

export async function updateEnabledContactFields(fields: string[]): Promise<string[]> {
  const response = await apiFetch(`${API_BASE_URL}/users/enabled-contact-fields`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ fields }),
  });

  const data = await handleResponse(response, 'Unable to update enabled contact fields.');
  return data?.enabled_contact_fields || fields;
}

// Issue #1997: the account-wide hide-empty display default. A per-contact
// override (api/contactFieldVisibility.ts) wins over it. Cosmetic only.
export async function getHideEmptyFields(): Promise<boolean> {
  const response = await apiFetch(`${API_BASE_URL}/users/enabled-contact-fields`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });

  const data = await handleResponse(response, 'Unable to get the hide-empty setting.');
  return data?.hide_empty_fields === true;
}

export async function updateHideEmptyFields(hideEmpty: boolean): Promise<boolean> {
  const response = await apiFetch(`${API_BASE_URL}/users/hide-empty-fields`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ hide_empty_fields: hideEmpty }),
  });

  const data = await handleResponse(response, 'Unable to update the hide-empty setting.');
  return data?.hide_empty_fields === true;
}

// T90: points users.self_contact_vcard_uid at one of the caller's own
// contacts, or clears it with a null vcard_uid. The backend 404s a uid that
// doesn't resolve to a non-deleted contact owned by the caller.
export async function updateSelfContact(vcardUid: string | null): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/users/me/self-contact`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ vcard_uid: vcardUid }),
  });

  await handleResponse(response, 'Unable to update self contact.');
}

// --- N8 two-factor auth (issue #158) ---

export interface TwoFactorStatus {
  enabled: boolean;
}

export interface TwoFactorSetupResult {
  secret: string;
  otpauth_url: string;
}

export interface RecoveryCodesResult {
  recovery_codes: string[];
}

export async function getTwoFactorStatus(): Promise<TwoFactorStatus> {
  const response = await apiFetch(`${API_BASE_URL}/users/2fa/status`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });

  const data = await handleResponse(response, 'Unable to load two-factor status.');
  return { enabled: !!data.enabled };
}

// Issue #1337: a passkey-only account already holds a second factor, so the
// backend refuses setup without a live `proof` (recovery code or passkey
// assertion). The first factor needs none.
export async function setupTwoFactor(proof?: SecondFactorProof): Promise<TwoFactorSetupResult> {
  const response = await apiFetch(`${API_BASE_URL}/users/2fa/setup`, {
    method: 'POST',
    headers: getAuthHeaders(),
    ...(proof ? { body: JSON.stringify(proof) } : {}),
  });

  const data = await handleResponse(response, 'Unable to start two-factor setup.');
  return { secret: data.secret, otpauth_url: data.otpauth_url };
}

export async function confirmTwoFactor(code: string): Promise<RecoveryCodesResult> {
  const response = await apiFetch(`${API_BASE_URL}/users/2fa/confirm`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify({ code }),
  });

  const data = await handleResponse(response, 'Unable to enable two-factor authentication.');
  return { recovery_codes: data.recovery_codes || [] };
}

export async function disableTwoFactor(code: string): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/users/2fa/disable`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify({ code }),
  });

  await handleResponse(response, 'Unable to disable two-factor authentication.');
}

// Issue #1354: the proof is a code string, or `{assertion}` from a passkey
// (the only proof a passkey-only account with spent recovery codes can give).
export async function regenerateRecoveryCodes(
  proof: string | SecondFactorProof,
): Promise<RecoveryCodesResult> {
  const response = await apiFetch(`${API_BASE_URL}/users/2fa/recovery-codes/regenerate`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(typeof proof === 'string' ? { code: proof } : proof),
  });

  const data = await handleResponse(response, 'Unable to regenerate recovery codes.');
  return { recovery_codes: data.recovery_codes || [] };
}

// Issue #3206: the account's ordered favourite countries (ISO 3166-1 alpha-2).
// Display-only: the country picker lists them first.
export async function getFavoriteCountries(): Promise<string[]> {
  const response = await apiFetch(`${API_BASE_URL}/users/favorite-countries`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });
  const data = await handleResponse(response, 'Unable to get favourite countries.');
  return Array.isArray(data?.favorite_countries) ? data.favorite_countries : [];
}
