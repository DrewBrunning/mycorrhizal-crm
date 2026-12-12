import { expect, test } from 'vitest';
import { errorEnvelope, mockApi, setupMswServer } from '../test/mswServer';
import { getBirthdayFilter, putBirthdayFilter } from './birthdayFilter';

setupMswServer();

test('getBirthdayFilter GETs the caller’s filter', async () => {
  const calls = mockApi('get', '/users/me/birthday-filter', { mode: 'all', circle_ids: [] });
  await expect(getBirthdayFilter()).resolves.toEqual({ mode: 'all', circle_ids: [] });
  expect(calls[0].method).toBe('GET');
  expect(calls[0].url).toBe('/api/v1/users/me/birthday-filter');
});

test('putBirthdayFilter PUTs the whole filter', async () => {
  const body = { mode: 'exclude' as const, circle_ids: ['c1'] };
  const calls = mockApi('put', '/users/me/birthday-filter', body);
  await expect(putBirthdayFilter(body)).resolves.toEqual(body);
  expect(calls[0].method).toBe('PUT');
  expect(calls[0].body).toEqual(body);
});

test('a failed response is thrown as an API error', async () => {
  mockApi('get', '/users/me/birthday-filter', errorEnvelope(400, 'VALIDATION_ERROR', 'nope'));
  await expect(getBirthdayFilter()).rejects.toBeTruthy();
  mockApi('put', '/users/me/birthday-filter', errorEnvelope(400, 'VALIDATION_ERROR', 'nope'));
  await expect(putBirthdayFilter({ mode: 'all', circle_ids: [] })).rejects.toBeTruthy();
});
