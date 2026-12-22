// Saved contact-list views API (issue #3835): named per-user filter+sort
// combinations stored server-side so they follow the user across devices.
import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

export interface SavedContactViewInput {
  name: string;
  search: string;
  circle_id: string | null;
  favorites: boolean;
  has_contact_info: boolean;
  include_archived: boolean;
  sort: 'name' | 'updated_at';
  order: 'asc' | 'desc';
}

export interface SavedContactView extends SavedContactViewInput {
  id: string;
  // The circle's current name; null when the view has no circle or the circle
  // no longer exists.
  circle_name: string | null;
  created_at: string;
  updated_at: string;
}

const CONTACT_VIEWS_URL = `${API_BASE_URL}/contact-views`;

export async function listSavedContactViews(): Promise<SavedContactView[]> {
  const response = await apiFetch(CONTACT_VIEWS_URL, { headers: getAuthHeaders() });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.contact_views || [];
}

export async function createSavedContactView(
  input: SavedContactViewInput,
): Promise<SavedContactView> {
  const response = await apiFetch(CONTACT_VIEWS_URL, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.contact_view;
}

export async function renameSavedContactView(id: string, name: string): Promise<SavedContactView> {
  const response = await apiFetch(`${CONTACT_VIEWS_URL}/${id}`, {
    method: 'PATCH',
    headers: getAuthHeaders(),
    body: JSON.stringify({ name }),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json(); // raw view, not wrapped -- unlike create
}

export async function deleteSavedContactView(id: string): Promise<void> {
  const response = await apiFetch(`${CONTACT_VIEWS_URL}/${id}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}
