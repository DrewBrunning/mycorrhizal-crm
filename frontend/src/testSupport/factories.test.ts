// Issue #3510: proves the factories return the real exported types, accept
// partial overrides, and are deterministic. The `expectTypeOf` calls are
// compile-time assertions -- tsc fails here if a factory drifts from its API
// type (that is the fail-first check in the PR).
import { describe, expect, expectTypeOf, test } from 'vitest';
import type { Activity } from '../api/activities';
import type { Contact } from '../api/contacts';
import type { Note } from '../api/notes';
import type { RelationshipEdge } from '../api/relationshipEdges';
import type { Reminder } from '../api/reminders';
import type { SearchResult } from '../api/search';
import {
  makeActivity,
  makeContact,
  makeNote,
  makeRelationshipEdge,
  makeReminder,
  makeSearchResult,
} from './factories';

describe('typed factories', () => {
  test('each builder returns its real exported wire type', () => {
    expectTypeOf(makeContact()).toEqualTypeOf<Contact>();
    expectTypeOf(makeSearchResult()).toEqualTypeOf<SearchResult>();
    expectTypeOf(makeActivity()).toEqualTypeOf<Activity>();
    expectTypeOf(makeNote()).toEqualTypeOf<Note>();
    expectTypeOf(makeReminder()).toEqualTypeOf<Reminder>();
    expectTypeOf(makeRelationshipEdge()).toEqualTypeOf<RelationshipEdge>();
  });

  test('defaults are deterministic and copied from the contract fixtures', () => {
    expect(makeContact()).toMatchObject({
      ID: 11,
      uid: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
      firstname: 'Fixture',
      lastname: 'Primary',
      is_favorite: false,
    });
    expect(makeActivity()).toMatchObject({
      ID: 2,
      title: 'Fixture activity',
      date: '2026-08-20T18:00:00Z',
    });
    expect(makeNote()).toMatchObject({
      ID: 2,
      content: 'Contract fixture note',
      contact_id: 11,
    });
    expect(makeReminder()).toMatchObject({
      ID: 2,
      message: 'Fixture reminder',
      recurrence: 'once',
      remind_at: '2026-08-22T00:00:00Z',
    });
    expect(makeSearchResult()).toEqual({
      query: '',
      contacts: [],
      notes: [],
      activities: [],
      entities: [],
    });
    expect(makeRelationshipEdge()).toMatchObject({
      id: '4535c2cb-34a1-4471-a195-ad18f7957a49',
      type: 'friend_of',
      status: 'confirmed',
    });
  });

  test('overrides win without mutating the defaults of a later call', () => {
    const contact = makeContact({ ID: 42, firstname: 'Ada', is_favorite: true });
    expect(contact).toMatchObject({ ID: 42, firstname: 'Ada', is_favorite: true });
    expect(contact.lastname).toBe('Primary');
    expect(makeContact().ID).toBe(11);

    const note = makeNote({ ID: 7, content: 'override' });
    expect(note).toMatchObject({ ID: 7, content: 'override', date: '2026-08-20T18:00:00Z' });
    expect(makeNote().ID).toBe(2);
  });

  test('fresh collections per call', () => {
    expect(makeSearchResult().contacts).not.toBe(makeSearchResult().contacts);
    expect(makeSearchResult().notes).not.toBe(makeSearchResult().notes);
  });

  test('search note hits use the wire key id, not the old ID typo', () => {
    const result = makeSearchResult({
      query: 'ada',
      notes: [{ id: 1, content: 'a note', date: '2026-01-01T00:00:00Z' }],
    });
    expect(result.notes[0].id).toBe(1);
    expect(result.notes[0]).not.toHaveProperty('ID');
  });
});
