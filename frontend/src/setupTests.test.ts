import { createServer, type Server } from 'node:http';
import type { AddressInfo } from 'node:net';
import { afterAll, beforeAll, expect, test } from 'vitest';
import { isJsdomEnvironment } from './setupTests';

// Issue #4137: the jsdom workarounds in setupTests.ts (relative-URL resolution
// and AbortSignal stripping) must keep applying in the jsdom tier even after
// they are confined to jsdom. A loopback server exercises the installed fetch
// wrapper itself (msw replaces global fetch and would bypass the wrapper). The
// real-browser tier's own regression test lives in
// setupTests.browser.test.tsx.
let server: Server;
let baseUrl: string;
let lastRequestPath = '';
const originalLocationDescriptor = Object.getOwnPropertyDescriptor(window, 'location');

beforeAll(async () => {
  server = createServer((request, response) => {
    lastRequestPath = request.url ?? '';
    response.writeHead(200, { 'content-type': 'application/json' });
    response.end(JSON.stringify({ ok: true }));
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address() as AddressInfo;
  baseUrl = `http://127.0.0.1:${port}/`;
  Object.defineProperty(window, 'location', {
    configurable: true,
    value: { href: baseUrl },
  });
});

afterAll(async () => {
  if (originalLocationDescriptor) {
    Object.defineProperty(window, 'location', originalLocationDescriptor);
  } else {
    Reflect.deleteProperty(window, 'location');
  }
  await new Promise<void>((resolve, reject) => {
    server.close((error) => (error ? reject(error) : resolve()));
  });
});

test('runs in the jsdom environment', () => {
  expect(isJsdomEnvironment()).toBe(true);
});

test('relative fetch URLs resolve against window.location in jsdom', async () => {
  const response = await fetch('/probe?from=setup');

  expect(response.ok).toBe(true);
  expect(await response.json()).toEqual({ ok: true });
  expect(lastRequestPath).toBe('/probe?from=setup');
});

test('fetch strips AbortSignal in jsdom so a pre-aborted signal still succeeds', async () => {
  const controller = new AbortController();
  controller.abort();

  const response = await fetch('/signal-probe', { signal: controller.signal });

  expect(response.ok).toBe(true);
  expect(await response.json()).toEqual({ ok: true });
  expect(lastRequestPath).toBe('/signal-probe');
});
