import { describe, expect, test } from 'vitest';
import { API_BASE_URL, apiFetch } from '../api/client';
import { errorEnvelope, mockApi, NO_BODY, setupMswServer, setupNativeMultipart } from './mswServer';

setupMswServer();
const makeFile = setupNativeMultipart();

describe('mswServer harness', () => {
  test('captures method, url, headers and JSON body through apiFetch', async () => {
    const calls = mockApi('post', '/thing', { ok: true });
    const res = await apiFetch(`${API_BASE_URL}/thing?a=1`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'If-Match': '3' },
      body: JSON.stringify({ x: 1 }),
    });
    expect(await res.json()).toEqual({ ok: true });
    expect(calls).toHaveLength(1);
    expect(calls[0].method).toBe('POST');
    expect(calls[0].url).toBe('/api/v1/thing?a=1');
    expect(calls[0].search.get('a')).toBe('1');
    expect(calls[0].headers.get('if-match')).toBe('3');
    expect(calls[0].body).toEqual({ x: 1 });
  });

  test('captures multipart form bodies and non-JSON text bodies', async () => {
    const form = new FormData();
    form.append('file', makeFile('hi', 'a.txt'));
    const calls = mockApi('post', '/up');
    await apiFetch(`${API_BASE_URL}/up`, { method: 'POST', body: form });
    expect(calls[0].form).toBeDefined();
    expect(((calls[0].form as FormData).get('file') as File).name).toBe('a.txt');

    const t = mockApi('put', '/txt');
    await apiFetch(`${API_BASE_URL}/txt`, { method: 'PUT', body: 'not json' });
    expect(t[0].body).toBe('not json');
  });

  test('errorEnvelope builds the backend error shape', async () => {
    mockApi('get', '/bad', errorEnvelope(422, 'VALIDATION_ERROR', 'nope', { f: 'req' }));
    const res = await apiFetch(`${API_BASE_URL}/bad`);
    expect(res.status).toBe(422);
    expect(await res.json()).toEqual({
      error: { code: 'VALIDATION_ERROR', message: 'nope', details: { f: 'req' } },
      request_id: 'req-test',
    });
  });

  // A violated contract throws inside the handler, which msw turns into a 500:
  // the request fails at the call site instead of later on a stale mock.
  describe('request contracts (#3511)', () => {
    test('a matching url and body is answered normally', async () => {
      mockApi('post', '/c', { ok: 1 }, { url: '/api/v1/c?a=1', body: { x: 1 } });
      const res = await apiFetch(`${API_BASE_URL}/c?a=1`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ x: 1 }),
      });
      expect(res.status).toBe(200);
    });

    test('a different query string fails the request', async () => {
      mockApi('get', '/c', {}, { url: '/api/v1/c?a=1' });
      const res = await apiFetch(`${API_BASE_URL}/c?a=2`);
      expect(res.status).toBe(500);
    });

    test('NO_BODY rejects a request that carries a body', async () => {
      mockApi('post', '/c', {}, { body: NO_BODY });
      const res = await apiFetch(`${API_BASE_URL}/c`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ x: 1 }),
      });
      expect(res.status).toBe(500);
    });

    test('NO_BODY accepts a request with no body', async () => {
      mockApi('post', '/c', {}, { body: NO_BODY });
      const res = await apiFetch(`${API_BASE_URL}/c`, { method: 'POST' });
      expect(res.status).toBe(200);
    });

    test('a different JSON body fails the request', async () => {
      mockApi('post', '/c', {}, { body: { x: 1 } });
      const res = await apiFetch(`${API_BASE_URL}/c`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ x: 2 }),
      });
      expect(res.status).toBe(500);
    });
  });
});
