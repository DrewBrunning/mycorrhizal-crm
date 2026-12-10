// Reminder-related API calls
import {
  API_BASE_URL,
  apiFetch,
  getAuthHeaders,
  getConditionalHeaders,
  parseErrorResponse,
} from './client';
import { withViewerTimezone } from './viewerTimezone';

export interface Reminder {
  ID: number;
  message: string;
  by_mail: boolean | null; // nullable column (*bool, no omitempty)
  remind_at: string; // ISO date string
  recurrence: 'once' | 'weekly' | 'monthly' | 'quarterly' | 'six-months' | 'yearly';
  reoccur_from_completion: boolean | null; // nullable column (*bool, no omitempty)
  completed: boolean;
  email_sent: boolean;
  last_sent?: string | null; // ISO date string; null until first sent
  contact_id: number;
  CreatedAt?: string;
  UpdatedAt?: string;
  DeletedAt?: string | null;
  // Issue #591: monotonic per-row write counter, read-only (ADR 0006).
  revision?: number;
  // Issue #2915: set on machine-synthesized occasion reminders; the views
  // render those through the localized occasion title.
  occasion_obligation_id?: string;
}

export interface ReminderFormData {
  message: string;
  by_mail: boolean | null; // nullable column (*bool, no omitempty)
  remind_at: string; // ISO date string
  recurrence: 'once' | 'weekly' | 'monthly' | 'quarterly' | 'six-months' | 'yearly';
  reoccur_from_completion: boolean | null; // nullable column (*bool, no omitempty)
  contact_id: number;
}

export interface RemindersResponse {
  reminders: Reminder[];
}

export interface ReminderCompletion {
  ID: number;
  reminder_id?: number;
  contact_id: number;
  message: string;
  completed_at: string;
  CreatedAt?: string;
  UpdatedAt?: string;
}

export interface CompletionsResponse {
  completions: ReminderCompletion[];
}

// Get all of the user's reminders (the backend returns them unpaginated)
export async function listAllReminders(): Promise<Reminder[]> {
  const response = await apiFetch(`${API_BASE_URL}/reminders`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data: RemindersResponse = await response.json();
  return data.reminders || [];
}

// Get upcoming reminders (next 7 days or at least next 10 reminders)
export async function getUpcomingReminders(): Promise<Reminder[]> {
  const response = await apiFetch(withViewerTimezone(`${API_BASE_URL}/reminders/upcoming`), {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data: RemindersResponse = await response.json();
  return data.reminders || [];
}

// Get reminders for a specific contact
export async function getRemindersForContact(contactId: number): Promise<Reminder[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${contactId}/reminders`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data: RemindersResponse = await response.json();
  return data.reminders || [];
}

// Create a new reminder
export async function createReminder(
  contactId: number,
  reminderData: ReminderFormData,
): Promise<Reminder> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${contactId}/reminders`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(reminderData),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data = await response.json();
  return data.reminder;
}

// Update an existing reminder
export async function updateReminder(
  reminderId: number,
  reminderData: Partial<ReminderFormData>,
  revision?: number,
): Promise<Reminder> {
  const response = await apiFetch(`${API_BASE_URL}/reminders/${reminderId}`, {
    method: 'PUT',
    headers: getConditionalHeaders(revision),
    body: JSON.stringify(reminderData),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data = await response.json();
  return data.reminder;
}

// Complete a reminder (marks as done and reschedules if recurring)
export async function completeReminder(
  reminderId: number,
): Promise<{ message: string; reminder?: Reminder }> {
  const response = await apiFetch(`${API_BASE_URL}/reminders/${reminderId}/complete`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// Skip a reminder (reschedules recurring reminders without recording completion)
export async function skipReminder(
  reminderId: number,
): Promise<{ message: string; reminder?: Reminder }> {
  const response = await apiFetch(`${API_BASE_URL}/reminders/${reminderId}/complete?skip=true`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// Delete a reminder
export async function deleteReminder(reminderId: number, revision?: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/reminders/${reminderId}`, {
    method: 'DELETE',
    headers: getConditionalHeaders(revision),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }
}

// Get reminder completions for a specific contact
export async function getCompletionsForContact(contactId: number): Promise<ReminderCompletion[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${contactId}/reminder-completions`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data: CompletionsResponse = await response.json();
  return data.completions || [];
}

// Delete a reminder completion
export async function deleteCompletion(completionId: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/reminder-completions/${completionId}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }
}
