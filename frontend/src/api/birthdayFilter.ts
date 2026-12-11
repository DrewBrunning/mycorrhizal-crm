// Per-user upcoming-birthdays filter by circle (issue #3441). A user with no
// saved filter is "all": every contact with a birthday is listed.
import type { BirthdayFilter } from '../generated/openapi';
import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

export type { BirthdayFilter };
export type BirthdayFilterMode = BirthdayFilter['mode'];

const FILTER_URL = `${API_BASE_URL}/users/me/birthday-filter`;

export async function getBirthdayFilter(): Promise<BirthdayFilter> {
  const response = await apiFetch(FILTER_URL, { headers: getAuthHeaders() });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

export async function putBirthdayFilter(input: BirthdayFilter): Promise<BirthdayFilter> {
  const response = await apiFetch(FILTER_URL, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}
