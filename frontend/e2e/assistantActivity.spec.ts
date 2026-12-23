import type { APIRequestContext } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  createTestContact,
  deleteTestContact,
  expect,
  LOGGED_OUT,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, APP_ORIGIN } from './global-setup';

// Issue #3351 (part of #3152): the assistant activity view, end to end. An MCP
// token with only the `mcp` scope makes one successful read and one write that
// the server refuses for the missing `api:write` scope; both calls must appear
// in Settings -> Assistant activity, the result filter must narrow the list,
// and the detail dialog must show only the allow-listed masked parameters --
// never the bearer token or free text.
//
// The recording/masking matrix (every result class, truncation, retention,
// planted secrets at rest) is owned by the Go call-recorder tests. This proves
// a real streamable-HTTP /mcp request reaches the recorder and the shipped
// Settings surface renders it.

interface ApiTokenResponse {
  id: number;
  token: string;
}

async function createMcpToken(request: APIRequestContext, name: string): Promise<ApiTokenResponse> {
  const resp = await request.post(`${API_BASE_URL}/api-tokens`, {
    data: { name, scopes: ['mcp'], expires_in_days: 30 },
  });
  expect(resp.ok(), `POST api-tokens failed: ${resp.status()}`).toBeTruthy();
  return (await resp.json()) as ApiTokenResponse;
}

interface JsonRpcResponse {
  result?: {
    isError?: boolean;
    content?: Array<{ type: string; text?: string }>;
  };
  error?: { message?: string };
}

async function mcpToolCall(
  api: APIRequestContext,
  id: number,
  name: string,
  args: Record<string, unknown>,
): Promise<JsonRpcResponse> {
  const resp = await api.post('/mcp', {
    headers: { Accept: 'application/json, text/event-stream' },
    data: { jsonrpc: '2.0', id, method: 'tools/call', params: { name, arguments: args } },
  });
  expect(
    resp.ok(),
    `MCP tools/call ${name} failed: ${resp.status()} ${await resp.text()}`,
  ).toBeTruthy();
  return (await resp.json()) as JsonRpcResponse;
}

function textOf(body: JsonRpcResponse): string {
  return (body.result?.content ?? []).map((c) => c.text ?? '').join(' ');
}

test.describe('Assistant activity (#3351)', { tag: '@v190-web' }, () => {
  test('records a read and a refused write, filters them, and masks parameters', async ({
    page,
    request,
    playwright,
  }) => {
    const suffix = Date.now();
    const tokenName = `e2e-assistant-${suffix}`;
    const firstname = `E2EFixtureAssistant${suffix}`;
    const contact = await createTestContact(request, {
      firstname,
      lastname: 'Target',
    });
    let token: ApiTokenResponse | undefined;

    try {
      token = await createMcpToken(request, tokenName);

      const bearer = await playwright.request.newContext({
        baseURL: APP_ORIGIN,
        storageState: LOGGED_OUT,
        extraHTTPHeaders: { Authorization: `Bearer ${token.token}` },
      });
      try {
        // One read: succeeds under the mcp-only scope.
        const read = await mcpToolCall(bearer, 1, 'search_contacts', {
          query: firstname,
          limit: 5,
        });
        expect(read.error).toBeUndefined();
        expect(read.result?.isError).toBeFalsy();
        expect(textOf(read)).toContain(firstname);

        // One write: refused because the token lacks api:write.
        const refused = await mcpToolCall(bearer, 2, 'favourite_contact', {
          id: contact.ID,
        });
        expect(refused.result?.isError).toBe(true);
        expect(textOf(refused)).toContain('api:write');
      } finally {
        await bearer.dispose();
      }

      await page.goto('/settings/privacy');
      await waitForLoading(page);

      const table = page.getByRole('table', { name: 'Assistant activity' });
      await expect(table).toBeVisible({ timeout: 15000 });

      // Exactly the two calls made above: newest first (the refused write),
      // then the read. The header row is the third.
      const rows = table.getByRole('row');
      await expect(rows).toHaveCount(3);
      await expect(rows.nth(1)).toContainText('favourite_contact');
      await expect(rows.nth(1)).toContainText('Refused');
      await expect(rows.nth(2)).toContainText('search_contacts');
      await expect(rows.nth(2)).toContainText('Succeeded');
      // The credential is named, but the secret is never rendered.
      await expect(table).toContainText(tokenName);
      await expect(page.getByText(token.token)).toHaveCount(0);

      // --- Result filter narrows the list to the refused write ---
      const filters = page.getByRole('form', { name: 'Filter assistant activity' });
      await filters.getByLabel('Result').click();
      await page.getByRole('option', { name: 'Refused' }).click();
      const filtered = page.waitForResponse(
        (r) => {
          const url = new URL(r.url());
          return (
            r.request().method() === 'GET' &&
            url.pathname.endsWith('/mcp-calls') &&
            url.searchParams.get('result') === 'refused'
          );
        },
        { timeout: 15000 },
      );
      await filters.getByRole('button', { name: 'Apply filters' }).click();
      await filtered;

      await expect(table.getByRole('row')).toHaveCount(2);
      await expect(table).toContainText('favourite_contact');
      await expect(table).not.toContainText('search_contacts');
      await expect(page.getByText('Showing 1 call')).toBeVisible();

      // Reset restores both calls.
      const cleared = page.waitForResponse(
        (r) => {
          const url = new URL(r.url());
          return (
            r.request().method() === 'GET' &&
            url.pathname.endsWith('/mcp-calls') &&
            !url.searchParams.has('result')
          );
        },
        { timeout: 15000 },
      );
      await filters.getByRole('button', { name: 'Reset filters' }).click();
      await cleared;
      await expect(table.getByRole('row')).toHaveCount(3);

      // --- Detail: only masked parameters, never the token ---
      await table.getByRole('button', { name: /^View details for favourite_contact/ }).click();
      const detail = page.getByRole('dialog', { name: 'Assistant call details' });
      await expect(detail).toBeVisible();
      await expect(
        detail.getByText('Masked summary: ids, counts, limits, dates and field names only.'),
      ).toBeVisible();
      const params = detail.getByLabel('Parameters');
      await expect(params).toBeVisible({ timeout: 15000 });
      await expect(params).toContainText(`"id": ${contact.ID}`);
      await expect(detail).not.toContainText(token.token);
      await assertNoBlockingA11yViolations(page, '[role="dialog"]');
      await detail.getByRole('button', { name: 'Close' }).click();
      await expect(detail).toBeHidden();
    } finally {
      if (token) await request.delete(`${API_BASE_URL}/api-tokens/${token.id}`).catch(() => {});
      await deleteTestContact(request, contact.ID);
    }
  });
});
