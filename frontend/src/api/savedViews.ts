// Saved contact-list views API (issue #3835): named per-user filter+sort
// combinations stored server-side so they follow the user across devices.
import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

export type SavedContactViewSort = 'name' | 'updated_at';
export type SavedContactViewOrder = 'asc' | 'desc';

export interface SavedContactView {
  id: string;
  name: string;
  search: string;
  circle: string;
  favorites: boolean;
  has_contact_info: boolean;
  include_archived: boolean;
  sort: SavedContactViewSort;
  order: SavedContactViewOrder;
  created_at: string;
  updated_at: string;
}

export interface SavedContactViewInput {
  name: string;
  search: string;
  circle: string;
  favorites: boolean;
  has_contact_info: boolean;
  include_archived: boolean;
  sort: SavedContactViewSort;
  order: SavedContactViewOrder;
}

const SAVED_VIEWS_URL = `${API_BASE_URL}/saved-views`;

export async function listSavedContactViews(): Promise<SavedContactView[]> {
  const response = await apiFetch(SAVED_VIEWS_URL, { headers: getAuthHeaders() });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.saved_views || [];
}

export async function createSavedContactView(
  input: SavedContactViewInput,
): Promise<SavedContactView> {
  const response = await apiFetch(SAVED_VIEWS_URL, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.saved_view;
}

export async function updateSavedContactView(
  id: string,
  input: SavedContactViewInput,
): Promise<SavedContactView> {
  const response = await apiFetch(`${SAVED_VIEWS_URL}/${id}`, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json(); // raw view, not wrapped -- unlike create
}

export async function deleteSavedContactView(id: string): Promise<void> {
  const response = await apiFetch(`${SAVED_VIEWS_URL}/${id}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}
