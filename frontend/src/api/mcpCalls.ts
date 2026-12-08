import { API_BASE_URL, apiFetch, getAuthHeaders } from './client';
import { handleResponse } from './errorHandling';

// The caller's MCP call history ("assistant activity", issue #3351, ADR 0047
// section 5). Read-only and owner-scoped: another account's id is a 404.

// Hardcoded mirror of backend/openapi.yaml's McpCallResult enum (frontend
// trap #4); keep in sync by hand.
export type McpCallResult = 'succeeded' | 'refused' | 'invalid' | 'error' | 'interrupted';

export const MCP_CALL_RESULTS: McpCallResult[] = [
  'succeeded',
  'refused',
  'invalid',
  'error',
  'interrupted',
];

export interface McpCallItem {
  id: number;
  api_token_id: number | null;
  token_name: string;
  credential_kind: 'api_token' | 'session';
  tool: string;
  operation: string;
  result: McpCallResult;
  // A plain string, not an enum: the backend may add codes, and the UI falls
  // back to showing the raw code for one it has no text for.
  reason_code: string;
  duration_ms: number;
  request_id: string | null;
  params_truncated: boolean;
  response_truncated: boolean;
  created_at: string;
}

export interface McpCallDetail extends McpCallItem {
  params: Record<string, unknown>;
  response: Record<string, unknown>;
}

export interface McpCallList {
  items: McpCallItem[];
  next_cursor: string;
  limit: number;
}

export interface McpCallFilters {
  tool?: string;
  result?: McpCallResult | '';
  /** `YYYY-MM-DD` or RFC 3339. */
  since?: string;
  until?: string;
  limit?: number;
  cursor?: string;
}

export async function listMcpCalls(filters: McpCallFilters = {}): Promise<McpCallList> {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(filters)) {
    if (value !== undefined && value !== '') params.set(key, String(value));
  }
  const query = params.toString();
  const response = await apiFetch(`${API_BASE_URL}/mcp-calls${query ? `?${query}` : ''}`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });
  const data = await handleResponse(response, 'Unable to load assistant activity.');
  return {
    items: data?.items || [],
    next_cursor: data?.next_cursor || '',
    limit: data?.limit ?? 0,
  };
}

export async function getMcpCall(id: number): Promise<McpCallDetail> {
  const response = await apiFetch(`${API_BASE_URL}/mcp-calls/${encodeURIComponent(id)}`, {
    method: 'GET',
    headers: getAuthHeaders(),
  });
  const data = await handleResponse(response, 'Unable to load this call.');
  return { ...data, params: data.params ?? {}, response: data.response ?? {} } as McpCallDetail;
}
