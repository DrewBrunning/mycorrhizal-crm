import { API_BASE_URL, apiFetch, getAuthHeaders } from './client';
import { handleResponse } from './errorHandling';

// Issue #722's device-grant lifecycle, presented for management in issue
// #3301. A grant is one device enrolled for biometric sign-in; the server
// never returns the token, only the display metadata.
export interface DeviceGrant {
  id?: number;
  label?: string;
  created_at?: string;
  last_used_at?: string | null;
  revoked_at?: string | null;
}

export interface DeviceGrantsListResponse {
  device_grants: DeviceGrant[];
}

export interface RevokeAllDeviceGrantsResponse {
  revoked: number;
}

export async function getDeviceGrants(): Promise<DeviceGrantsListResponse> {
  const response = await apiFetch(`${API_BASE_URL}/auth/device/grants`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });
  const data = await handleResponse(response, 'Unable to load enrolled devices.');
  return { device_grants: data?.device_grants || [] };
}

/** Revoke one enrolled device. Its next grant exchange fails closed. */
export async function revokeDeviceGrant(id: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/auth/device/grants/${encodeURIComponent(id)}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  await handleResponse(response, 'Unable to revoke the device.');
}

/** Revoke every device enrolled for biometric sign-in on this account. */
export async function revokeAllDeviceGrants(): Promise<RevokeAllDeviceGrantsResponse> {
  const response = await apiFetch(`${API_BASE_URL}/auth/device/grants/revoke-all`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });
  const data = await handleResponse(response, 'Unable to revoke enrolled devices.');
  return data as RevokeAllDeviceGrantsResponse;
}
