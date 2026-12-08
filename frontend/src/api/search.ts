// Full-text search API (T11): search across contacts, notes,
// interactions, and entities. Backed by backend FTS5; user-scoped server-side.

import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';
import type { EntityKind, EntitySensitivity } from './entities';

export interface SearchContactHit {
  id: number;
  uid: string;
  firstname: string;
  lastname: string;
  nickname?: string;
  fn?: string;
  primary_email?: string;
  primary_phone?: string;
  birthday?: string;
  org?: string;
  photo?: string;
  photo_thumbnail?: string;
  archived?: boolean;
  snippet?: string;
  // Issue #2744: which of the contact's own fields the query matched, in the server's
  // fixed order. Omitted when the server reports nothing. Mirror of the openapi enum.
  matched_on?: ('name' | 'organization' | 'email' | 'phone' | 'address' | 'custom_field')[];
  // Issue #3158: custom-field match. matched_field_sensitivity 'private' means label only
  // (no excerpt). Secret values never match. Absent on older servers.
  matched_field?: string;
  matched_field_sensitivity?: 'normal' | 'private';
  excerpt?: string;
}

export interface SearchNoteHit {
  id: number;
  content: string;
  date: string;
  contact_id?: number | null;
  contact_name?: string;
  snippet?: string;
}

export interface SearchActivityHit {
  id: number;
  title: string;
  description?: string;
  location?: string;
  date: string;
  type?: string;
  uuid?: string;
  snippet?: string;
}

// A reusable entity (organisation, place or pet) matched by name (#2472).
export interface SearchEntityHit {
  id: string;
  kind: EntityKind;
  name: string;
  sensitivity: EntitySensitivity;
  // Issue #2744/#3158: ["name"], gaining "custom_field" when a custom-field value matched.
  matched_on?: ('name' | 'custom_field')[];
  matched_field?: string;
  matched_field_sensitivity?: 'normal' | 'private';
  excerpt?: string;
}

export interface SearchResult {
  query: string;
  // Canonical relation token when the whole query is a registry synonym
  // ("brother" -> sibling_of).
  resolved_relation?: string;
  contacts: SearchContactHit[];
  notes: SearchNoteHit[];
  activities: SearchActivityHit[];
  entities: SearchEntityHit[];
}

export async function searchAll(query: string, limit?: number): Promise<SearchResult> {
  const queryParams = new URLSearchParams({ q: query });
  if (limit != null) queryParams.append('limit', String(limit));
  const response = await apiFetch(`${API_BASE_URL}/search?${queryParams.toString()}`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

export async function rebuildSearchIndex(): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/admin/search/rebuild`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}
