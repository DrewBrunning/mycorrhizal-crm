// Issues #257 + #266: pins web's parsing of the backend's documented
// response contract.
//
// Two checks per fixture, both against the raw fixture JSON (per CLAUDE.md
// frontend trap 8: decoding into a typed struct/interface first makes
// "absent" and "[]" indistinguishable, which is exactly why the existing
// regression test for that bug passed anyway):
//  1. Raw-JSON assertions that the array-shaped keys the trap is about are
//     actually present as arrays on the wire, not omitted.
//  2. Feed that same raw JSON through the real exported adapter
//     (getContacts/getContactDetail/getDashboard) via a stubbed fetch, and
//     assert the parsed result still carries those arrays through. This is
//     the layer that exercises production code, not just the fixture --
//     dashboard.ts's getDashboard() in particular does zero client-side
//     normalization (unlike contactDetail.ts), so a backend regression from
//     always-`[]` to sometimes-absent surfaces here as `undefined`.
//
// (An earlier draft of this file tried a compile-time `raw satisfies
// ResponseType` pin instead. Dropped: GET /contacts and GET /dashboard both
// return wire shapes distinct from their post-adapter TS types by design
// (summaryToLegacyContact's rename, the dashboard composite's raw
// gorm-style embed), and any Card-shaped nested field with a string-literal
// union type (NameComponent.kind, etc.) fails a raw-JSON-import `satisfies`
// check on literal-widening grounds alone, unrelated to any real bug. Not
// worth the false-positive noise for what raw-JSON assertions already
// cover.)
//
// Fixtures live in /testdata/contract-fixtures/ (shared with the Android
// suite -- see that directory's README) and are GENERATED from
// backend/openapi.yaml's response examples by `go run ./cmd/gencontract`,
// not hand-written or hand-captured. When the spec's examples change, the
// drift test backend/contract_fixtures_test.go fails until they are
// regenerated.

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
import householdsListRaw from '@testdata/contract-fixtures/households-list.json';
import lifeEventsListRaw from '@testdata/contract-fixtures/life-events-list.json';
import contractManifestRaw from '@testdata/contract-fixtures/manifest.json';
import occasionEventsListRaw from '@testdata/contract-fixtures/occasion-events-list.json';
import relationshipEdgesListRaw from '@testdata/contract-fixtures/relationship-edges-list.json';
import searchRaw from '@testdata/contract-fixtures/search.json';
import tagsListRaw from '@testdata/contract-fixtures/tags-list.json';
import { afterEach, describe, expect, test, vi } from 'vitest';
import type { GraphResponse } from '../types/graph';
import { getActivities } from './activities';
import { listCircles } from './circles';
import { getContactDetail } from './contactDetail';
import { getContactCounts, getContacts } from './contacts';
import { getDashboard } from './dashboard';
import { type EntityListResponse, listEntities } from './entities';
import { type GraphConnectionsResponse, getConnections, getGraph } from './graph';
import { type HouseholdListResponse, listHouseholds } from './households';
import { getLifeEvents } from './lifeEvents';
import { getContactNotes } from './notes';
import { getOccasionEvents } from './occasionEvents';
import { getRelationshipEdges } from './relationshipEdges';
import { getRemindersForContact } from './reminders';
import { type SearchResult, searchAll } from './search';
import { listTags } from './tags';

afterEach(() => {
  vi.unstubAllGlobals();
});

function stubFetchOnce(body: unknown): void {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce({ ok: true, json: async () => body }));
}

// The table below looks collections up by key, so it needs an index signature;
// the API functions return their real named interfaces.
const asCollections = <T>(value: T): Record<string, unknown> =>
  value as unknown as Record<string, unknown>;

// Issue #3508: a generated fixture with no consumer is dead weight that will
// silently rot. The generator's manifest is the source of truth for what
// exists; this registry is the source of truth for who reads it. A new pin
// without an entry here fails the test below with the bare filename.
const WEB_FIXTURE_CONSUMERS = [
  'activities-list.json',
  'circles-list.json',
  'contact-counts.json',
  'contact-detail.json',
  'contact-notes.json',
  'contact-reminders.json',
  'contacts-list.json',
  'dashboard.json',
  'entities-list.json',
  'graph-connections.json',
  'graph.json',
  'households-list.json',
  'life-events-list.json',
  'occasion-events-list.json',
  'relationship-edges-list.json',
  'search.json',
  'tags-list.json',
] as const;

// The two capability examples are parsed by Android's ContractFixtureTest
// (getHealth, via the shared resources.srcDirs copy) rather than this suite.
const EXTERNAL_FIXTURE_CONSUMERS: Record<string, string> = {
  'health.json': 'android/core/network ContractFixtureTest.getHealth',
  'health-embedded.json': 'android/core/network ContractFixtureTest.getHealth',
  // Error envelopes (issue #3469) are parsed by Android's ApiClient error mapping.
  'error-validation.json': 'android/core/network ContractFixtureTest (error envelopes)',
  'error-lockout-429.json': 'android/core/network ContractFixtureTest (error envelopes)',
  'error-412.json': 'android/core/network ContractFixtureTest (error envelopes)',
};

describe('contract fixtures: every generated fixture has a consumer', () => {
  test('the generated manifest and the consumer registry cover each other', () => {
    const generated = contractManifestRaw.fixtures;
    expect(generated.length).toBeGreaterThan(0);

    const registered = new Set<string>([
      ...WEB_FIXTURE_CONSUMERS,
      ...Object.keys(EXTERNAL_FIXTURE_CONSUMERS),
    ]);

    for (const filename of generated) {
      expect(
        registered.has(filename),
        `generated fixture ${filename} has no consumer: wire it into this suite or declare its external consumer`,
      ).toBe(true);
    }
    for (const filename of registered) {
      expect(
        generated,
        `${filename} is registered as consumed but the generator does not emit it`,
      ).toContain(filename);
    }
  });
});

describe('contract fixtures: GET /contacts', () => {
  test('the raw capture has contacts as an array', () => {
    expect(Array.isArray(contactsListRaw.contacts)).toBe(true);
    expect(contactsListRaw.contacts.length).toBeGreaterThan(0);
  });

  test('getContacts parses a real list response', async () => {
    stubFetchOnce(contactsListRaw);

    const result = await getContacts({});

    expect(Array.isArray(result.contacts)).toBe(true);
    expect(result.contacts.length).toBe(contactsListRaw.contacts.length);
    // archived/is_favorite are documented as never-omitempty (default
    // false, always on the wire) -- pin every row actually carries them as
    // booleans, not undefined.
    for (const contact of result.contacts) {
      expect(typeof contact.archived).toBe('boolean');
      expect(typeof contact.is_favorite).toBe('boolean');
    }
  });
});

describe('contract fixtures: GET /contacts/counts', () => {
  test('getContactCounts parses the three quick-filter totals', async () => {
    stubFetchOnce(contactCountsRaw);

    const result = await getContactCounts({ search: 'fixture' });

    expect(result).toEqual(contactCountsRaw);
    expect(typeof result.all).toBe('number');
    expect(typeof result.favorites).toBe('number');
    expect(typeof result.has_contact_info).toBe('number');
  });
});

describe('contract fixtures: GET /contacts/:id/detail', () => {
  const arrayFields = [
    'notes',
    'activities',
    'completions',
    'reminders',
    'relationship_edges',
    'life_events',
    'agenda',
    'gifts',
    'field_values',
    'external_identities',
    'external_activities',
    'circles',
    'tags',
  ] as const;

  test('the raw capture has every collection block as an array', () => {
    for (const key of arrayFields) {
      expect(Array.isArray(contactDetailRaw[key]), `${key} should be an array`).toBe(true);
    }
    // immich is absent (not null) when the capturing user has no Immich
    // config -- pin the absence itself, not just "falsy".
    expect('immich' in contactDetailRaw).toBe(false);
  });

  test('getContactDetail parses a real, richly-populated response', async () => {
    stubFetchOnce(contactDetailRaw);

    const result = await getContactDetail(1);

    for (const key of arrayFields) {
      expect(Array.isArray(result[key])).toBe(true);
      expect(result[key]).toEqual(contactDetailRaw[key]);
    }
    expect(result.immich).toBeUndefined();
  });
});

describe('contract fixtures: GET /dashboard', () => {
  const arrayFields = [
    'birthdays',
    'random_contacts',
    'upcoming_reminders',
    'overdue',
    'favorites',
    'reach_out_suggestions',
    'contact_sync_conflicts',
  ] as const;

  test('the raw capture has every block as an array, never absent', () => {
    for (const key of arrayFields) {
      expect(Array.isArray(dashboardRaw[key]), `${key} should be an array`).toBe(true);
    }
  });

  test('getDashboard parses a real composite response', async () => {
    stubFetchOnce(dashboardRaw);

    const result = await getDashboard();

    for (const key of arrayFields) {
      expect(Array.isArray(result[key]), `${key} should be an array after parsing`).toBe(true);
      expect(result[key]).toEqual(dashboardRaw[key]);
    }
  });
});

// List endpoints: each fixture is the spec's `example:` for that endpoint's
// 200 response. Two checks per endpoint, mirroring the ones above: every
// collection key is a non-empty array on the raw wire (trap 8: absent and []
// are indistinguishable after decoding), and the real API function parses it
// through unchanged (row count and row contents preserved).
describe('contract fixtures: list endpoints', () => {
  const cases: Array<{
    name: string;
    raw: Record<string, unknown>;
    // Every collection key the endpoint returns. Search and graph are
    // composite, so one row pins all of their arrays.
    keys: readonly string[];
    parse: () => Promise<unknown>;
    // The parsed response's collections. Most endpoints return the envelope;
    // getRemindersForContact unwraps `reminders` to a bare array.
    collections: (parsed: unknown) => Record<string, unknown>;
  }> = [
    {
      name: 'GET /contacts/:id/notes',
      raw: contactNotesRaw,
      keys: ['notes'],
      parse: () => getContactNotes(11),
      collections: (p) => p as { notes: unknown },
    },
    {
      name: 'GET /activities',
      raw: activitiesListRaw,
      keys: ['activities'],
      parse: () => getActivities({}),
      collections: (p) => p as { activities: unknown },
    },
    {
      name: 'GET /contacts/:id/reminders',
      raw: contactRemindersRaw,
      keys: ['reminders'],
      parse: () => getRemindersForContact(11),
      collections: (p) => ({ reminders: p }),
    },
    {
      name: 'GET /relationship-edges',
      raw: relationshipEdgesListRaw,
      keys: ['relationship_edges'],
      parse: () => getRelationshipEdges({ contactId: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f' }),
      collections: (p) => p as { relationship_edges: unknown },
    },
    {
      name: 'GET /life-events',
      raw: lifeEventsListRaw,
      keys: ['life_events'],
      parse: () => getLifeEvents(),
      collections: (p) => p as { life_events: unknown },
    },
    {
      name: 'GET /circles',
      raw: circlesListRaw,
      keys: ['circles'],
      parse: () => listCircles(),
      collections: (p) => p as { circles: unknown },
    },
    {
      name: 'GET /tags',
      raw: tagsListRaw,
      keys: ['tags'],
      parse: () => listTags(),
      collections: (p) => p as { tags: unknown },
    },
    {
      name: 'GET /occasion-events',
      raw: occasionEventsListRaw,
      keys: ['occasion_events'],
      parse: () => getOccasionEvents(),
      collections: (p) => p as { occasion_events: unknown },
    },
    // Issue #3508: the composite/collection endpoints this suite did not pin.
    {
      name: 'GET /search',
      raw: searchRaw,
      keys: ['contacts', 'notes', 'activities', 'entities'],
      parse: () => searchAll('Fixture'),
      collections: (p) => asCollections(p as SearchResult),
    },
    {
      name: 'GET /graph',
      raw: graphRaw,
      keys: ['nodes', 'edges', 'entity_nodes', 'entity_edges'],
      parse: () => getGraph({ includeEntities: true }),
      collections: (p) => asCollections(p as GraphResponse),
    },
    {
      name: 'GET /graph/connections',
      raw: graphConnectionsRaw,
      keys: ['chains'],
      parse: () => getConnections({ from: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f' }),
      collections: (p) => asCollections(p as GraphConnectionsResponse),
    },
    {
      name: 'GET /households',
      raw: householdsListRaw,
      keys: ['households', 'members'],
      parse: () => listHouseholds({ include_members: true }),
      collections: (p) => asCollections(p as HouseholdListResponse),
    },
    {
      name: 'GET /entities',
      raw: entitiesListRaw,
      keys: ['entities'],
      parse: () => listEntities({}),
      collections: (p) => asCollections(p as EntityListResponse),
    },
  ];

  for (const c of cases) {
    test(`${c.name}: every collection is a non-empty array and parses through`, async () => {
      for (const key of c.keys) {
        const rows = c.raw[key];
        expect(Array.isArray(rows), `${key} should be an array on the raw wire`).toBe(true);
        expect((rows as unknown[]).length, `${key} should not be empty`).toBeGreaterThan(0);
      }

      stubFetchOnce(c.raw);
      const parsed = c.collections(await c.parse());

      for (const key of c.keys) {
        expect(Array.isArray(parsed[key]), `${key} should still be an array after parsing`).toBe(
          true,
        );
        expect(parsed[key], `${key} should survive parsing unchanged`).toEqual(c.raw[key]);
      }
    });
  }

  // Trap-8 pins the conformance check found: nullable-on-the-wire fields the
  // TS types used to declare non-null.
  test('an unfiled note carries contact_id: null, not absent', () => {
    const unfiled = contactNotesRaw.notes.find(
      (n: { contact_id?: number | null }) => n.contact_id === null,
    );
    expect(unfiled).toBeDefined();
    expect('contact_id' in (unfiled as object)).toBe(true);
  });

  test('a reminder can carry by_mail: null (nullable column)', () => {
    expect(contactRemindersRaw.reminders[0].by_mail).toBeNull();
    expect(contactRemindersRaw.reminders[0].last_sent).toBeNull();
  });
});

// Issue #3508: representative-field checks on the four new composite fixtures,
// decoding each through the production API function's declared TS type.
describe('contract fixtures: search, graph, households and entities fields', () => {
  test('GET /search decodes into SearchResult with one hit per section', async () => {
    stubFetchOnce(searchRaw);

    const result: SearchResult = await searchAll('Fixture');

    expect(result.query).toBe('Fixture');
    expect(result.resolved_relation).toBe('sibling_of');
    expect(result.contacts[0]).toMatchObject({
      id: 11,
      firstname: 'Fixture',
      lastname: 'Primary',
      archived: false,
      matched_on: ['name', 'email'],
    });
    // contact_id is nullable on the wire: the unfiled note keeps the key.
    expect(result.notes.map((note) => note.contact_id)).toEqual([11, null]);
    expect(result.activities[0]).toMatchObject({
      id: 2,
      uuid: '56c3cf8a-2c2e-4e9d-a5c4-fa0081de1d32',
      title: 'Fixture activity',
    });
    expect(result.entities[0]).toMatchObject({
      kind: 'organisation',
      name: 'Fixture Org',
      sensitivity: 'normal',
      matched_on: ['name'],
    });
    expect(result.entities[1]).toMatchObject({ kind: 'place', sensitivity: 'private' });
  });

  test('GET /graph decodes into GraphResponse with contact, activity and entity nodes', async () => {
    stubFetchOnce(graphRaw);

    const graph: GraphResponse = await getGraph({ includeEntities: true });

    expect(graph.scoped).toBe(true);
    expect(graph.from_vcard_uid).toBe('458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f');
    expect(graph.depth).toBe(2);
    expect(graph.nodes.find((node) => node.id === 'c-11')).toMatchObject({
      type: 'contact',
      label: 'Fixture Primary',
      health_score: 72,
      health_band: 'moss',
      deceased: false,
    });
    expect(graph.nodes.find((node) => node.id === 'c-12')?.health_score).toBeNull();
    expect(graph.edges[0]).toMatchObject({ type: 'relationship', source: 'c-11', target: 'c-12' });
    expect(graph.entity_nodes?.[0]).toMatchObject({
      kind: 'organisation',
      label: 'Fixture Org',
    });
    // `role` is documented on the wire but not in the current hand-written
    // GraphResponse type, so pin it on the parsed object directly.
    expect((graph.entity_edges?.[0] as unknown as { role?: string } | undefined)?.role).toBe(
      'employee',
    );
  });

  test('GET /graph/connections decodes chains and their steps', async () => {
    stubFetchOnce(graphConnectionsRaw);

    const connections: GraphConnectionsResponse = await getConnections({
      from: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
      depth: 3,
      relation: 'sibling_of',
    });

    expect(connections.from_name).toBe('Fixture Primary');
    expect(connections.depth).toBe(3);
    expect(connections.chains.map((chain) => chain.depth)).toEqual([1, 2]);
    expect(connections.chains[0]).toMatchObject({
      target_id: 12,
      target_vcard_uid: '0836c948-4c37-4ac8-bb27-358936e6b67c',
      target_name: 'Fixture Sibling',
      health_band: 'moss',
      deceased: false,
    });
    expect(connections.chains[0].steps[0]).toMatchObject({
      contact_vcard_uid: '0836c948-4c37-4ac8-bb27-358936e6b67c',
      contact_name: 'Fixture Sibling',
      relation: 'sibling_of',
    });
    // contact_id is on the wire (and now in the spec) but not in the current
    // hand-written GraphChainStep type.
    expect((connections.chains[0].steps[0] as unknown as { contact_id?: number }).contact_id).toBe(
      12,
    );
  });

  test('GET /households decodes the page and its members', async () => {
    stubFetchOnce(householdsListRaw);

    const page: HouseholdListResponse = await listHouseholds({ include_members: true });

    expect(page.total).toBe(1);
    expect(page.next_cursor).toBe('');
    expect(page.limit).toBe(25);
    expect(page.households[0]).toMatchObject({
      id: '5f0c2a1e-8b3d-4c6a-9e2f-1a2b3c4d5e6f',
      name: 'The Fixture Family',
      type: 'family_unit',
    });
    expect(page.households[0].address?.full).toBe('742 Evergreen Terrace, Springfield');
    expect(page.members?.[0]).toMatchObject({
      household_id: '5f0c2a1e-8b3d-4c6a-9e2f-1a2b3c4d5e6f',
      member_vcard_uid: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
      role: 'adult',
    });
    // `sync` is part of the documented response but not the hand-written TS
    // type; pin its mode on the raw JSON.
    expect(householdsListRaw.sync.mode).toBe('full_resync');
  });

  test('GET /entities decodes the page and each entity kind', async () => {
    stubFetchOnce(entitiesListRaw);

    const page: EntityListResponse = await listEntities({});

    expect(page.limit).toBe(25);
    expect(page.next_cursor).toBe('');
    expect(page.entities[0]).toMatchObject({
      kind: 'organisation',
      name: 'Fixture Org',
      sensitivity: 'normal',
      revision: 1,
      link_count: 2,
    });
    expect(page.entities[0].core).toEqual(entitiesListRaw.entities[0].core);
    expect(page.entities[1]).toMatchObject({
      kind: 'place',
      name: 'Fixture Park',
      sensitivity: 'private',
      link_count: 0,
    });
  });
});

// MAINT-02 (issue #491): the web client must tolerate unknown response
// fields. Adding a response field is the canonical additive (non-breaking)
// change, and a client that rejects unknown fields silently converts every
// additive change into a breaking one — so this property is a client-side
// requirement, asserted here. Each fixture is parsed as-is AND with a
// not-yet-existent field injected at the top level and on a nested contact;
// parsing must succeed and every known field must survive.
describe('MAINT-02: unknown response fields are ignored, never fatal', () => {
  const injectUnknownFields = <T>(value: T): T => {
    if (Array.isArray(value)) {
      return value.map((item) => injectUnknownFields(item)) as T;
    }
    if (value && typeof value === 'object') {
      const out: Record<string, unknown> = { ...(value as Record<string, unknown>) };
      if (!('__maint02_unknown_field__' in out)) {
        out['__maint02_unknown_field__'] = { nested: ['a', 1, null] };
      }
      for (const [k, v] of Object.entries(out)) {
        if (k !== '__maint02_unknown_field__') {
          out[k] = injectUnknownFields(v);
        }
      }
      return out as T;
    }
    return value;
  };

  test('GET /contacts parses a response with an unknown top-level and nested field', async () => {
    stubFetchOnce(injectUnknownFields(contactsListRaw));

    const result = await getContacts({});

    expect(result.contacts.length).toBe(contactsListRaw.contacts.length);
    for (const contact of result.contacts) {
      expect(typeof contact.archived).toBe('boolean');
      expect(typeof contact.is_favorite).toBe('boolean');
    }
  });

  test('GET /contacts/:id/detail parses a response with an unknown field', async () => {
    stubFetchOnce(injectUnknownFields(contactDetailRaw));

    const result = await getContactDetail(1);

    const arrayFields = [
      'notes',
      'activities',
      'completions',
      'reminders',
      'relationship_edges',
      'life_events',
      'agenda',
      'gifts',
      'field_values',
      'external_identities',
      'external_activities',
      'circles',
      'tags',
    ] as const;
    for (const key of arrayFields) {
      expect(Array.isArray(result[key]), `${key} should still be an array`).toBe(true);
    }
  });

  test('GET /dashboard parses a response with an unknown field', async () => {
    stubFetchOnce(injectUnknownFields(dashboardRaw));

    const result = await getDashboard();

    expect(Array.isArray(result.birthdays)).toBe(true);
    expect(Array.isArray(result.upcoming_reminders)).toBe(true);
    expect(Array.isArray(result.favorites)).toBe(true);
  });
});
