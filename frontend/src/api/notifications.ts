// Notification channel API calls — N9: per-user ntfy/Gotify config, the per-user
// channel toggles, per-channel test notifications, and Web Push device
// registrations. The channels listed here must stay in sync with the backend
// models.AllNotificationChannels (no dynamic type-list endpoint exists).
import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

export type NotificationChannel = 'email' | 'ntfy' | 'gotify' | 'push';

export interface NotificationConfig {
  ntfy_url: string;
  ntfy_topic: string;
  ntfy_has_token: boolean;
  gotify_url: string;
  gotify_has_token: boolean;
  notify_ntfy: boolean;
  notify_gotify: boolean;
  notify_push: boolean;
  vapid_public_key: string;
}

export interface NotificationConfigInput {
  ntfy_url?: string;
  ntfy_topic?: string;
  // Write-only: empty on update keeps the stored token.
  ntfy_token?: string;
  // True removes the stored ntfy token.
  clear_ntfy_token?: boolean;
  gotify_url?: string;
  // Write-only: empty on update keeps the stored token.
  gotify_token?: string;
  notify_ntfy?: boolean;
  notify_gotify?: boolean;
  notify_push?: boolean;
}

export interface PushSubscription {
  id: number;
  endpoint: string;
  p256dh: string;
  auth: string;
  device_label: string;
  created_at: string;
}

export interface PushSubscriptionInput {
  endpoint: string;
  p256dh: string;
  auth: string;
  device_label?: string;
}

export interface NotificationTestResult {
  ok: boolean;
  /** Failure reason class from the health-row vocabulary; present when ok is false. */
  reason?: string;
  /** `{status}` for an HTTP rejection; otherwise empty. */
  reason_params?: { status?: number };
}

// DeviceRegistration is a mobile push device token registered by a native
// client (M2, M2) — the FCM/APNS
// counterpart to PushSubscription's Web Push (VAPID) shape. The web app never
// registers a device; it only lists/deletes the ones the Android/iOS app
// registered.
export interface DeviceRegistration {
  id: number;
  token: string;
  client: 'fcm' | 'apns';
  device_label: string;
  created_at: string;
  updated_at: string;
}

export async function getNotificationConfig(): Promise<NotificationConfig> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/config`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

export async function saveNotificationConfig(
  input: NotificationConfigInput,
): Promise<NotificationConfig> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/config`, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

// Sends a test notification through the given channel using the user's saved
// config. A diagnosed failure (unconfigured, unreachable, private address
// blocked) is still a 200 with ok:false.
export async function testNotificationChannel(
  channel: NotificationChannel,
): Promise<NotificationTestResult> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/config/test`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify({ channel }),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

export async function getPushSubscriptions(): Promise<PushSubscription[]> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/push-subscriptions`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.subscriptions || [];
}

export async function createPushSubscription(
  input: PushSubscriptionInput,
): Promise<PushSubscription> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/push-subscriptions`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

export async function deletePushSubscription(id: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/push-subscriptions/${id}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}

// Mobile device registrations (M2). No create here — enrollment happens on
// the native client after it obtains a platform push token; the web app only
// views and deletes.
export async function getDeviceRegistrations(): Promise<DeviceRegistration[]> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/devices`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.devices || [];
}

export async function deleteDeviceRegistration(id: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/devices/${id}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}

// Per-user delivery health (issue #3157). The state strings, reason classes and
// device kinds below mirror the backend's services.ChannelState* /
// FailureReason* / TargetKind* constants and must stay in sync with them (and
// with the Android copy) — there is no dynamic type-list endpoint, by design.
export type ChannelHealthState = 'ok' | 'failing' | 'disabled';
export type DeviceKind = 'web' | 'fcm' | 'apns';

export interface DeviceHealth {
  kind: DeviceKind;
  id: number;
  label: string;
  state: ChannelHealthState;
  consecutive_failures: number;
  last_success_at: string | null;
  last_failure_at: string | null;
  reason: string;
  reason_params: { status?: number };
  disabled_at: string | null;
}

export interface ChannelHealth {
  channel: NotificationChannel;
  enabled: boolean;
  state: ChannelHealthState;
  consecutive_failures: number;
  last_success_at: string | null;
  last_failure_at: string | null;
  reason: string;
  reason_params: { status?: number };
  disabled_at: string | null;
  only_enabled_channel: boolean;
  devices: DeviceHealth[];
}

export interface NotificationHealth {
  auto_disable_enabled: boolean;
  failing_threshold: number;
  disable_threshold: number;
  email_bounce_handling: 'unavailable';
  channels: ChannelHealth[];
}

export interface ReenableResult {
  ok: boolean;
  /** Failure reason class from the health-row vocabulary; present when ok is false. */
  reason?: string;
  /** `{status}` for an HTTP rejection; otherwise empty. */
  reason_params?: { status?: number };
  health: NotificationHealth;
}

export async function getNotificationHealth(): Promise<NotificationHealth> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/health`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

// Clears a channel's (or one push device's) failure state and sends a test. A
// failed test is still a 200 with ok:false.
export async function reenableNotificationChannel(
  channel: NotificationChannel,
  target?: { kind: DeviceKind; id: number },
): Promise<ReenableResult> {
  const response = await apiFetch(`${API_BASE_URL}/notifications/health/reenable`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(
      target ? { channel, target_kind: target.kind, target_id: target.id } : { channel },
    ),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}
