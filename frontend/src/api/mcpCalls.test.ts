// Issue #3511: msw request contracts for the MCP call-history endpoint. The
// handler enforces the exact query string, which pins both the filter order and
// the empty-filter omission.
import { expect, test } from 'vitest';
import { errorEnvelope, mockApi, NO_BODY, setupMswServer } from '../test/mswServer';
import { getMcpCall, listMcpCalls } from './mcpCalls';

setupMswServer();

test('listMcpCalls omits empty filters and defaults a sparse response', async () => {
  const calls = mockApi(
    'get',
    '/mcp-calls',
    {},
    {
      url: '/api/v1/mcp-calls?result=error&since=2026-12-01&limit=10',
      body: NO_BODY,
    },
  );
  const page = await listMcpCalls({ tool: '', result: 'error', since: '2026-12-01', limit: 10 });
  expect(calls[0].url).toBe('/api/v1/mcp-calls?result=error&since=2026-12-01&limit=10');
  expect(page).toEqual({ items: [], next_cursor: '', limit: 0 });
});

test('listMcpCalls with no filters has no query string', async () => {
  const calls = mockApi(
    'get',
    '/mcp-calls',
    { items: [], next_cursor: 'c', limit: 25 },
    {
      url: '/api/v1/mcp-calls',
      body: NO_BODY,
    },
  );
  const page = await listMcpCalls();
  expect(calls[0].url).toBe('/api/v1/mcp-calls');
  expect(page.next_cursor).toBe('c');
});

test('getMcpCall defaults missing params/response and rejects on 404', async () => {
  const ok = mockApi(
    'get',
    '/mcp-calls/4',
    { id: 4, tool: 'x' },
    {
      url: '/api/v1/mcp-calls/4',
      body: NO_BODY,
    },
  );
  const detail = await getMcpCall(4);
  expect(ok[0].url).toBe('/api/v1/mcp-calls/4');
  expect(detail.params).toEqual({});
  expect(detail.response).toEqual({});

  const missing = mockApi('get', '/mcp-calls/5', errorEnvelope(404, 'NOT_FOUND', 'not found'), {
    url: '/api/v1/mcp-calls/5',
    body: NO_BODY,
  });
  await expect(getMcpCall(5)).rejects.toBeTruthy();
  expect(missing[0].url).toBe('/api/v1/mcp-calls/5');
});
