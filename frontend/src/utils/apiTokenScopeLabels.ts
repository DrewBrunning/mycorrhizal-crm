import type { ApiTokenAccessScope } from '../api/apiTokens';

/**
 * Translation keys describing a token's scopes, in a stable display order.
 * Read and write API access collapse into one label, and MCP write tools are
 * available only when the token has both `mcp` and `api:write` (ADR 0047).
 */
export function apiTokenScopeLabelKeys(scopes: ApiTokenAccessScope[]): string[] {
  const present = new Set(scopes);
  const keys: string[] = [];
  if (present.has('carddav')) keys.push('apiTokens.createDialog.scopeCardDAV');
  if (present.has('caldav')) keys.push('apiTokens.createDialog.scopeCalDAV');
  if (present.has('api:write')) {
    keys.push('apiTokens.createDialog.scopeAPIWrite');
  } else if (present.has('api:read')) {
    keys.push('apiTokens.createDialog.scopeAPIRead');
  }
  if (present.has('mcp')) {
    keys.push(
      present.has('api:write')
        ? 'apiTokens.createDialog.scopeMCPWrite'
        : 'apiTokens.createDialog.scopeMCP',
    );
  }
  return keys;
}
