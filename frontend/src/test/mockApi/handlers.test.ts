import activitiesListRaw from '@testdata/contract-fixtures/activities-list.json';
import circlesListRaw from '@testdata/contract-fixtures/circles-list.json';
import contactCountsRaw from '@testdata/contract-fixtures/contact-counts.json';
import contactDetailRaw from '@testdata/contract-fixtures/contact-detail.json';
import contactNotesRaw from '@testdata/contract-fixtures/contact-notes.json';
import contactRemindersRaw from '@testdata/contract-fixtures/contact-reminders.json';
import contactsListRaw from '@testdata/contract-fixtures/contacts-list.json';
import dashboardRaw from '@testdata/contract-fixtures/dashboard.json';
import entitiesListRaw from '@testdata/contract-fixtures/entities-list.json';
import graphRaw from '@testdata/contract-fixtures/graph.json';
import graphConnectionsRaw from '@testdata/contract-fixtures/graph-connections.json';
import healthRaw from '@testdata/contract-fixtures/health.json';
import householdsListRaw from '@testdata/contract-fixtures/households-list.json';
import lifeEventsListRaw from '@testdata/contract-fixtures/life-events-list.json';
import notesListRaw from '@testdata/contract-fixtures/notes-list.json';
import remindersListRaw from '@testdata/contract-fixtures/reminders-list.json';
import searchRaw from '@testdata/contract-fixtures/search.json';
import tagsListRaw from '@testdata/contract-fixtures/tags-list.json';
import { setupServer } from 'msw/node';
import { afterAll, afterEach, beforeAll, describe, expect, test } from 'vitest';
import { API_BASE_URL, apiFetch, getAuthHeaders } from '../../api/client';
import { handlers } from './handlers';

const server = setupServer(...handlers);

beforeAll(() => server.listen({ onUnhandledFrame: 'error' }));
afterEach(() => server.resetHandlers());
afterAll(() => server.close());

const mockedGets: Array<[string, unknown]> = [
  ['/health', healthRaw],
  [`${API_BASE_URL}/dashboard`, dashboardRaw],
  [`${API_BASE_URL}/contacts`, contactsListRaw],
  [`${API_BASE_URL}/contacts/counts`, contactCountsRaw],
  [`${API_BASE_URL}/contacts/11`, contactDetailRaw.contact],
  [`${API_BASE_URL}/contacts/11/detail`, contactDetailRaw],
  [`${API_BASE_URL}/contacts/11/notes`, contactNotesRaw],
  [`${API_BASE_URL}/notes`, notesListRaw],
  [`${API_BASE_URL}/activities`, activitiesListRaw],
  [`${API_BASE_URL}/contacts/11/activities`, activitiesListRaw],
  [`${API_BASE_URL}/circles`, circlesListRaw],
  [`${API_BASE_URL}/tags`, tagsListRaw],
  [`${API_BASE_URL}/reminders`, remindersListRaw],
  [`${API_BASE_URL}/contacts/11/reminders`, contactRemindersRaw],
  [`${API_BASE_URL}/households`, householdsListRaw],
  [`${API_BASE_URL}/entities`, entitiesListRaw],
  [`${API_BASE_URL}/graph`, graphRaw],
  [`${API_BASE_URL}/graph/connections?from=uid`, graphConnectionsRaw],
  [`${API_BASE_URL}/search?q=Fixture`, searchRaw],
  [`${API_BASE_URL}/life-events`, lifeEventsListRaw],
];

describe('mock API handlers', () => {
  for (const [url, expected] of mockedGets) {
    test(`GET ${url} returns its contract fixture`, async () => {
      const response = await apiFetch(url, { headers: getAuthHeaders() });
      expect(response.status).toBe(200);
      expect(await response.json()).toEqual(expected);
    });
  }

  test('POST /login accepts any credentials', async () => {
    const response = await apiFetch(`${API_BASE_URL}/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ identifier: 'anyone', password: 'anything' }),
    });
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({
      language: 'en',
      date_format: 'us',
      time_format: 'auto',
    });
  });

  test('POST /logout returns a logout response', async () => {
    const response = await apiFetch(`${API_BASE_URL}/logout`, { method: 'POST' });
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({ message: expect.any(String) });
  });

  test('GET /users/me returns the mock user', async () => {
    const response = await apiFetch(`${API_BASE_URL}/users/me`, {
      headers: getAuthHeaders(),
    });
    expect(response.status).toBe(200);
    expect(await response.json()).toMatchObject({
      id: 1,
      username: 'mockuser',
      is_admin: false,
      self_contact_vcard_uid: null,
    });
  });

  test('an unmocked write returns the standard 501 error envelope', async () => {
    const response = await apiFetch(`${API_BASE_URL}/contacts`, {
      method: 'POST',
      headers: getAuthHeaders(),
      body: JSON.stringify({}),
    });
    expect(response.status).toBe(501);
    expect(await response.json()).toMatchObject({
      error: {
        code: 'NOT_IMPLEMENTED',
        message: 'Not available in mock mode',
      },
      request_id: expect.any(String),
      timestamp: expect.any(String),
    });
  });

  test('an unmocked read returns the standard 501 error envelope', async () => {
    const response = await apiFetch(`${API_BASE_URL}/does-not-exist`, {
      headers: getAuthHeaders(),
    });
    expect(response.status).toBe(501);
    expect(await response.json()).toMatchObject({
      error: {
        code: 'NOT_IMPLEMENTED',
        message: 'Not available in mock mode',
      },
    });
  });
});
