import { afterEach, expect, test, vi } from 'vitest';
import { getMcpCall, listMcpCalls } from './mcpCalls';

afterEach(() => vi.unstubAllGlobals());

function stubFetch(status: number, body: unknown) {
  const spy = vi.fn(async () => ({
    ok: status < 300,
    status,
    text: async () => JSON.stringify(body),
    json: async () => body,
  }));
  vi.stubGlobal('fetch', spy);
  return spy;
}

test('listMcpCalls omits empty filters and defaults a sparse response', async () => {
  const spy = stubFetch(200, {});
  const page = await listMcpCalls({ tool: '', result: 'error', since: '2026-12-01', limit: 10 });
  const url = String((spy.mock.calls[0] as unknown[])[0]);
  expect(url).toContain('/mcp-calls?');
  expect(url).toContain('result=error');
  expect(url).toContain('since=2026-12-01');
  expect(url).toContain('limit=10');
  expect(url).not.toContain('tool=');
  expect(page).toEqual({ items: [], next_cursor: '', limit: 0 });
});

test('listMcpCalls with no filters has no query string', async () => {
  const spy = stubFetch(200, { items: [], next_cursor: 'c', limit: 25 });
  const page = await listMcpCalls();
  expect(String((spy.mock.calls[0] as unknown[])[0])).toMatch(/\/mcp-calls$/);
  expect(page.next_cursor).toBe('c');
});

test('getMcpCall defaults missing params/response and rejects on 404', async () => {
  stubFetch(200, { id: 4, tool: 'x' });
  const detail = await getMcpCall(4);
  expect(detail.params).toEqual({});
  expect(detail.response).toEqual({});
  stubFetch(404, { error: 'not found' });
  await expect(getMcpCall(5)).rejects.toBeTruthy();
});
