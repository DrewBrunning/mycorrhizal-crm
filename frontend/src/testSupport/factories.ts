// Typed test factories (issue #3510, part of #3466 item 3).
//
// Every builder returns the *real* exported wire type -- no `any`, no `as`,
// no `as unknown as`. Tests pass `Partial<T>` overrides; defaults are fixed,
// deterministic values copied from `testdata/contract-fixtures/*.json` (the
// same rows the contract-conformance tests parse), so a field rename in the
// API type breaks the test at compile time instead of hiding behind a cast.
//
// Add a builder only when more than one test needs the shape; one-off
// response envelopes stay inline so their expected fields are visible in the
// test that asserts them.

import type { Activity } from '../api/activities';
import type { Contact } from '../api/contacts';
import type { Note } from '../api/notes';
import type { RelationshipEdge } from '../api/relationshipEdges';
import type { Reminder } from '../api/reminders';
import type { SearchResult } from '../api/search';

// Flat legacy contact shape (src/api/contacts.ts), derived from the
// `contacts-list.json` fixture's primary row: primary_email/primary_phone map
// to the flat `email`/`phone` fields and fn is assembled from first+last.
export function makeContact(overrides: Partial<Contact> = {}): Contact {
  return {
    ID: 11,
    uid: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
    firstname: 'Fixture',
    lastname: 'Primary',
    nickname: 'Fix',
    email: 'fixture.primary@example.com',
    phone: '+1 555-0100',
    birthday: '1990-06-15',
    archived: false,
    is_favorite: false,
    ...overrides,
  };
}

// No /search contract fixture exists yet (#3466 item 2 adds one); an empty,
// deterministic result is the neutral default. Pass `notes`/`activities`/
// `contacts` overrides to populate hits.
export function makeSearchResult(overrides: Partial<SearchResult> = {}): SearchResult {
  return {
    query: '',
    contacts: [],
    notes: [],
    activities: [],
    entities: [],
    ...overrides,
  };
}

// From `activities-list.json`.
export function makeActivity(overrides: Partial<Activity> = {}): Activity {
  return {
    ID: 2,
    uuid: '56c3cf8a-2c2e-4e9d-a5c4-fa0081de1d32',
    title: 'Fixture activity',
    description: '',
    location: '',
    date: '2026-08-20T18:00:00Z',
    CreatedAt: '2026-08-21T00:08:43Z',
    UpdatedAt: '2026-08-21T00:08:43Z',
    revision: 1,
    ...overrides,
  };
}

// From `contact-notes.json` (the filed row).
export function makeNote(overrides: Partial<Note> = {}): Note {
  return {
    ID: 2,
    content: 'Contract fixture note',
    date: '2026-08-20T18:00:00Z',
    contact_id: 11,
    CreatedAt: '2026-08-21T00:08:42Z',
    UpdatedAt: '2026-08-21T00:08:42Z',
    revision: 1,
    ...overrides,
  };
}

// From `contact-reminders.json`.
export function makeReminder(overrides: Partial<Reminder> = {}): Reminder {
  return {
    ID: 2,
    message: 'Fixture reminder',
    by_mail: null,
    remind_at: '2026-08-22T00:00:00Z',
    recurrence: 'once',
    reoccur_from_completion: false,
    completed: false,
    email_sent: false,
    last_sent: null,
    contact_id: 11,
    CreatedAt: '2026-08-21T00:08:44Z',
    UpdatedAt: '2026-08-21T00:08:44Z',
    revision: 1,
    ...overrides,
  };
}

// From `relationship-edges-list.json`.
export function makeRelationshipEdge(overrides: Partial<RelationshipEdge> = {}): RelationshipEdge {
  return {
    id: '4535c2cb-34a1-4471-a195-ad18f7957a49',
    source_id: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
    target_id: '0836c948-4c37-4ac8-bb27-358936e6b67c',
    type: 'friend_of',
    directional: false,
    source: 'user-confirmed',
    confidence: 1,
    status: 'confirmed',
    sensitivity: 'normal',
    created_at: '2026-08-21T00:08:50Z',
    updated_at: '2026-08-21T00:08:50Z',
    ...overrides,
  };
}
