// Issue #4138: browser/mock API handlers. Static read endpoints replay the
// shared contract fixtures; auth endpoints are small typed hand-written
// responses; every other API request answers 501 with the standard envelope.
// Writes are deliberately not simulated.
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
import { HttpResponse, http } from 'msw';
import { API_BASE_URL } from '../../api/client';
import type { CurrentUserResponse, LoginResponse, LogoutResponse } from '../../generated/openapi';

const mockLoginResponse: LoginResponse = {
  language: 'en',
  date_format: 'us',
  time_format: 'auto',
};

const mockLogoutResponse: LogoutResponse = {
  message: 'Logged out',
};

const mockUser: CurrentUserResponse = {
  id: 1,
  username: 'mockuser',
  email: 'mockuser@example.com',
  is_admin: false,
  language: 'en',
  date_format: 'us',
  time_format: 'auto',
  enabled_contact_fields: null,
  self_contact_vcard_uid: null,
  allow_dav_password: true,
  has_password: true,
  favorite_countries: [],
  created_at: '2026-09-28T12:00:00Z',
  updated_at: '2026-09-28T12:00:00Z',
};

function notAvailableInMockMode() {
  return HttpResponse.json(
    {
      error: {
        code: 'NOT_IMPLEMENTED',
        message: 'Not available in mock mode',
      },
      request_id: 'mock-mode',
      timestamp: new Date().toISOString(),
    },
    { status: 501 },
  );
}

const api = (path: string) => `${API_BASE_URL}${path}`;

// Contract-fixture reads for the core pages, plus the hand-written auth
// responses. Order matters: the concrete /contacts/counts route must come
// before /contacts/:id, and the catch-all is last.
export const handlers = [
  http.get(/\/health$/, () => HttpResponse.json(healthRaw)),

  http.post(api('/login'), () => HttpResponse.json(mockLoginResponse)),
  http.post(api('/logout'), () => HttpResponse.json(mockLogoutResponse)),
  http.get(api('/users/me'), () => HttpResponse.json(mockUser)),

  http.get(api('/dashboard'), () => HttpResponse.json(dashboardRaw)),
  http.get(api('/contacts/counts'), () => HttpResponse.json(contactCountsRaw)),
  http.get(api('/contacts'), () => HttpResponse.json(contactsListRaw)),
  http.get(api('/contacts/:id/detail'), () => HttpResponse.json(contactDetailRaw)),
  http.get(api('/contacts/:id'), () => HttpResponse.json(contactDetailRaw.contact)),
  http.get(api('/contacts/:id/notes'), () => HttpResponse.json(contactNotesRaw)),
  http.get(api('/contacts/:id/activities'), () => HttpResponse.json(activitiesListRaw)),
  http.get(api('/contacts/:id/reminders'), () => HttpResponse.json(contactRemindersRaw)),
  http.get(api('/notes'), () => HttpResponse.json(notesListRaw)),
  http.get(api('/activities'), () => HttpResponse.json(activitiesListRaw)),
  http.get(api('/circles'), () => HttpResponse.json(circlesListRaw)),
  http.get(api('/tags'), () => HttpResponse.json(tagsListRaw)),
  http.get(api('/reminders'), () => HttpResponse.json(remindersListRaw)),
  http.get(api('/households'), () => HttpResponse.json(householdsListRaw)),
  http.get(api('/entities'), () => HttpResponse.json(entitiesListRaw)),
  http.get(api('/graph/connections'), () => HttpResponse.json(graphConnectionsRaw)),
  http.get(api('/graph'), () => HttpResponse.json(graphRaw)),
  http.get(api('/search'), () => HttpResponse.json(searchRaw)),
  http.get(api('/life-events'), () => HttpResponse.json(lifeEventsListRaw)),

  http.all(/\/api(?:\/|$)/, notAvailableInMockMode),
  http.all(/\/health(?:\/|$)/, notAvailableInMockMode),
  http.all(/\/\.well-known(?:\/|$)/, notAvailableInMockMode),
];
