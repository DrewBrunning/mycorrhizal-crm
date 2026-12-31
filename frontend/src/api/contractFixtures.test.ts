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
import carddavSyncScopePreviewRaw from '@testdata/contract-fixtures/carddav-sync-scope-preview.json';
import circlesListRaw from '@testdata/contract-fixtures/circles-list.json';
import contactCountsRaw from '@testdata/contract-fixtures/contact-counts.json';
import contactDetailRaw from '@testdata/contract-fixtures/contact-detail.json';
import contactMergePreviewRaw from '@testdata/contract-fixtures/contact-merge-preview.json';
import contactNotesRaw from '@testdata/contract-fixtures/contact-notes.json';
import contactRemindersRaw from '@testdata/contract-fixtures/contact-reminders.json';
import contactSharesIncomingRaw from '@testdata/contract-fixtures/contact-shares-incoming.json';
import contactSharesIncomingEmptyRaw from '@testdata/contract-fixtures/contact-shares-incoming-empty.json';
import contactSharesOutgoingRaw from '@testdata/contract-fixtures/contact-shares-outgoing.json';
import contactSharesOutgoingEmptyRaw from '@testdata/contract-fixtures/contact-shares-outgoing-empty.json';
import contactSubscriptionsListRaw from '@testdata/contract-fixtures/contact-subscriptions-list.json';
import contactsListRaw from '@testdata/contract-fixtures/contacts-list.json';
import dashboardRaw from '@testdata/contract-fixtures/dashboard.json';
import entitiesListRaw from '@testdata/contract-fixtures/entities-list.json';
import errorHouseholdAddressSensitiveSourceRaw from '@testdata/contract-fixtures/error-household-address-sensitive-source-409.json';
import graphRaw from '@testdata/contract-fixtures/graph.json';
import graphConnectionsRaw from '@testdata/contract-fixtures/graph-connections.json';
import householdApplyAddressAppliedRaw from '@testdata/contract-fixtures/household-apply-address-applied.json';
import householdApplyAddressPreviewRaw from '@testdata/contract-fixtures/household-apply-address-preview.json';
import householdsListRaw from '@testdata/contract-fixtures/households-list.json';
import lifeEventsListRaw from '@testdata/contract-fixtures/life-events-list.json';
import contractManifestRaw from '@testdata/contract-fixtures/manifest.json';
import mcpCallsListRaw from '@testdata/contract-fixtures/mcp-calls-list.json';
import mcpCallsListEmptyRaw from '@testdata/contract-fixtures/mcp-calls-list-empty.json';
import notesListRaw from '@testdata/contract-fixtures/notes-list.json';
import notesListEmptyRaw from '@testdata/contract-fixtures/notes-list-empty.json';
import notificationHealthRaw from '@testdata/contract-fixtures/notification-health.json';
import notificationHealthEmptyRaw from '@testdata/contract-fixtures/notification-health-empty.json';
import occasionEventsListRaw from '@testdata/contract-fixtures/occasion-events-list.json';
import occasionsUpcomingRaw from '@testdata/contract-fixtures/occasions-upcoming.json';
import occasionsUpcomingEmptyRaw from '@testdata/contract-fixtures/occasions-upcoming-empty.json';
import relationshipEdgesListRaw from '@testdata/contract-fixtures/relationship-edges-list.json';
import remindersListRaw from '@testdata/contract-fixtures/reminders-list.json';
import remindersListEmptyRaw from '@testdata/contract-fixtures/reminders-list-empty.json';
import searchRaw from '@testdata/contract-fixtures/search.json';
import systemEventsListRaw from '@testdata/contract-fixtures/system-events-list.json';
import systemEventsListEmptyRaw from '@testdata/contract-fixtures/system-events-list-empty.json';
import systemStatusRaw from '@testdata/contract-fixtures/system-status.json';
import tagsListRaw from '@testdata/contract-fixtures/tags-list.json';
import { afterEach, describe, expect, test, vi } from 'vitest';
import type { GraphResponse } from '../types/graph';
import { getActivities } from './activities';
import { previewCardDAVSyncScope } from './carddavSyncScope';
import { listCircles } from './circles';
import { ApiError } from './client';
import { getContactDetail } from './contactDetail';
import { commitContactMerge, previewContactMerge } from './contactMerge';
import {
  type ContactShareListResponse,
  getIncomingContactShares,
  getOutgoingContactShares,
} from './contactShares';
import { getContactSubscriptions } from './contactSubscriptions';
import { getContactCounts, getContacts } from './contacts';
import { getDashboard } from './dashboard';
import { type EntityListResponse, listEntities } from './entities';
import { type GraphConnectionsResponse, getConnections, getGraph } from './graph';
import { applyHouseholdAddress, type HouseholdListResponse, listHouseholds } from './households';
import { getLifeEvents } from './lifeEvents';
import { listMcpCalls, type McpCallList } from './mcpCalls';
import { getContactNotes, getUnassignedNotes, type NotesResponse } from './notes';
import { getNotificationHealth, type NotificationHealth } from './notifications';
import { getOccasionEvents } from './occasionEvents';
import { getUpcomingOccasions, type UpcomingOccasionsResponse } from './occasionObligations';
import { getRelationshipEdges } from './relationshipEdges';
import { getRemindersForContact, listAllReminders, type Reminder } from './reminders';
import { type SearchResult, searchAll } from './search';
import { getSystemEvents, type SystemEventsResponse } from './systemEvents';
import { getSystemStatus } from './systemStatus';
import { listTags } from './tags';

afterEach(() => {
  vi.unstubAllGlobals();
});

function stubFetchOnce(body: unknown): void {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => body,
      // handleResponse (used by mcpCalls) reads text(), not json().
      text: async () => JSON.stringify(body),
    }),
  );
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
  'carddav-sync-scope-preview.json',
  'circles-list.json',
  'contact-counts.json',
  'contact-detail.json',
  'contact-merge-preview.json',
  'contact-notes.json',
  'contact-reminders.json',
  'contact-shares-incoming-empty.json',
  'contact-shares-incoming.json',
  'contact-shares-outgoing-empty.json',
  'contact-shares-outgoing.json',
  'contact-subscriptions-list.json',
  'contacts-list.json',
  'dashboard.json',
  'entities-list.json',
  'error-household-address-sensitive-source-409.json',
  'graph-connections.json',
  'graph.json',
  'household-apply-address-applied.json',
  'household-apply-address-preview.json',
  'households-list.json',
  'life-events-list.json',
  'mcp-calls-list-empty.json',
  'mcp-calls-list.json',
  'notes-list-empty.json',
  'notes-list.json',
  'notification-health-empty.json',
  'notification-health.json',
  'occasion-events-list.json',
  'occasions-upcoming-empty.json',
  'occasions-upcoming.json',
  'relationship-edges-list.json',
  'reminders-list-empty.json',
  'reminders-list.json',
  'search.json',
  'system-events-list-empty.json',
  'system-events-list.json',
  'system-status.json',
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

// Issue #4446: the values the merge drops must reach the dialog.
describe('contract fixtures: contact merge', () => {
  test('previewContactMerge carries every not_carried value', async () => {
    stubFetchOnce(contactMergePreviewRaw);

    const result = await previewContactMerge(11, 12);

    expect(result).toEqual(contactMergePreviewRaw);
    expect(result.not_carried).toEqual([
      { field: 'pronouns', value: 'she/her' },
      { field: 'passthrough.vcard.X-CLUB', value: 'gold' },
      { field: 'card.language', value: 'de' },
    ]);
  });

  // The merge response repeats the preview's array under the same key.
  test('commitContactMerge carries not_carried', async () => {
    const { not_carried } = contactMergePreviewRaw;
    stubFetchOnce({ message: 'Contacts merged', contact: {}, not_carried });

    const result = await commitContactMerge(11, 12, { job_title: 'Analyst' });

    expect(result.not_carried).toEqual(not_carried);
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
// collection key is an array on the raw wire (trap 8: absent and [] are
// indistinguishable after decoding), and the real API function parses it
// through unchanged (row count and row contents preserved). Issue #3509 pins
// both the populated and the empty response for the endpoints it lists.
describe('contract fixtures: list endpoints', () => {
  const cases: Array<{
    name: string;
    raw: Record<string, unknown>;
    // Every collection key the endpoint returns. Search and graph are
    // composite, so one row pins all of their arrays.
    keys: readonly string[];
    parse: () => Promise<unknown>;
    // The parsed response's collections. Most endpoints return the envelope;
    // getRemindersForContact and listAllReminders unwrap `reminders`.
    collections: (parsed: unknown) => Record<string, unknown>;
    // Empty fixtures have no rows by design; all others must be non-empty.
    nonEmpty?: boolean;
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
    // Issue #3509: the remaining list endpoints, populated and empty. These are
    // exactly the responses a client crashes on when a backend change turns a
    // present [] into an absent key.
    {
      name: 'GET /reminders',
      raw: remindersListRaw,
      keys: ['reminders'],
      parse: () => listAllReminders(),
      collections: (p) => ({ reminders: p }),
    },
    {
      name: 'GET /reminders (empty)',
      raw: remindersListEmptyRaw,
      keys: ['reminders'],
      parse: () => listAllReminders(),
      collections: (p) => ({ reminders: p }),
      nonEmpty: false,
    },
    {
      name: 'GET /notes',
      raw: notesListRaw,
      keys: ['notes'],
      parse: () => getUnassignedNotes(),
      collections: (p) => p as { notes: unknown },
    },
    {
      name: 'GET /notes (empty)',
      raw: notesListEmptyRaw,
      keys: ['notes'],
      parse: () => getUnassignedNotes(),
      collections: (p) => p as { notes: unknown },
      nonEmpty: false,
    },
    {
      name: 'GET /occasions/upcoming',
      raw: occasionsUpcomingRaw,
      keys: ['occasions'],
      parse: () => getUpcomingOccasions(),
      collections: (p) => p as { occasions: unknown },
    },
    {
      name: 'GET /occasions/upcoming (empty)',
      raw: occasionsUpcomingEmptyRaw,
      keys: ['occasions'],
      parse: () => getUpcomingOccasions(),
      collections: (p) => p as { occasions: unknown },
      nonEmpty: false,
    },
    {
      name: 'GET /contact-shares/incoming',
      raw: contactSharesIncomingRaw,
      keys: ['contact_shares'],
      parse: () => getIncomingContactShares(),
      collections: (p) => asCollections(p as ContactShareListResponse),
    },
    {
      name: 'GET /contact-shares/incoming (empty)',
      raw: contactSharesIncomingEmptyRaw,
      keys: ['contact_shares'],
      parse: () => getIncomingContactShares(),
      collections: (p) => asCollections(p as ContactShareListResponse),
      nonEmpty: false,
    },
    {
      name: 'GET /contact-shares/outgoing',
      raw: contactSharesOutgoingRaw,
      keys: ['contact_shares'],
      parse: () => getOutgoingContactShares(),
      collections: (p) => asCollections(p as ContactShareListResponse),
    },
    {
      name: 'GET /contact-shares/outgoing (empty)',
      raw: contactSharesOutgoingEmptyRaw,
      keys: ['contact_shares'],
      parse: () => getOutgoingContactShares(),
      collections: (p) => asCollections(p as ContactShareListResponse),
      nonEmpty: false,
    },
    {
      name: 'GET /admin/system-events',
      raw: systemEventsListRaw,
      keys: ['system_events'],
      parse: () => getSystemEvents(),
      collections: (p) => asCollections(p as SystemEventsResponse),
    },
    {
      name: 'GET /admin/system-events (empty)',
      raw: systemEventsListEmptyRaw,
      keys: ['system_events'],
      parse: () => getSystemEvents(),
      collections: (p) => asCollections(p as SystemEventsResponse),
      nonEmpty: false,
    },
    {
      name: 'GET /notifications/health',
      raw: notificationHealthRaw,
      keys: ['channels'],
      parse: () => getNotificationHealth(),
      collections: (p) => asCollections(p as NotificationHealth),
    },
    {
      name: 'GET /notifications/health (empty)',
      raw: notificationHealthEmptyRaw,
      keys: ['channels'],
      parse: () => getNotificationHealth(),
      collections: (p) => asCollections(p as NotificationHealth),
      nonEmpty: false,
    },
    {
      name: 'GET /mcp-calls',
      raw: mcpCallsListRaw,
      keys: ['items'],
      parse: () => listMcpCalls(),
      collections: (p) => asCollections(p as McpCallList),
    },
    {
      name: 'GET /mcp-calls (empty)',
      raw: mcpCallsListEmptyRaw,
      keys: ['items'],
      parse: () => listMcpCalls(),
      collections: (p) => asCollections(p as McpCallList),
      nonEmpty: false,
    },
  ];

  for (const c of cases) {
    test(`${c.name}: every collection is an array and parses through`, async () => {
      for (const key of c.keys) {
        const rows = c.raw[key];
        expect(Array.isArray(rows), `${key} should be an array on the raw wire`).toBe(true);
        if (c.nonEmpty !== false) {
          expect((rows as unknown[]).length, `${key} should not be empty`).toBeGreaterThan(0);
        }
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
      uid: '458bc9ba-b9a7-4853-a3f8-d9cd907bbc9f',
      health_score: 72,
      health_band: 'moss',
      deceased: false,
    });
    expect(graph.nodes.find((node) => node.id === 'a-2')?.uid).toBeUndefined();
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

// Issue #3509: representative-field checks on each newly pinned response,
// decoding through the production API function's declared TS type so a drifted
// field name or widened enum fails at compile time as well as at runtime.
describe('contract fixtures: reminders, notes, occasions, shares, events, health and MCP fields', () => {
  test('GET /reminders decodes into Reminder[] with its nullable fields', async () => {
    stubFetchOnce(remindersListRaw);

    const result: Reminder[] = await listAllReminders();

    expect(result).toHaveLength(2);
    expect(result[0]).toMatchObject({
      ID: 42,
      message: 'Call the fixture contact',
      by_mail: true,
      recurrence: 'once',
      completed: false,
      contact_id: 11,
      revision: 1,
    });
    expect(result[0].last_sent).toBeNull();
    expect(result[1]).toMatchObject({
      ID: 43,
      by_mail: null,
      recurrence: 'yearly',
      reoccur_from_completion: true,
      email_sent: true,
    });
    expect(result[1].occasion_obligation_id).toBeDefined();
  });

  test('GET /reminders (empty) parses to an empty array', async () => {
    stubFetchOnce(remindersListEmptyRaw);

    expect(await listAllReminders()).toEqual([]);
  });

  test('GET /notes decodes into NotesResponse, including an unfiled note', async () => {
    stubFetchOnce(notesListRaw);

    const result: NotesResponse = await getUnassignedNotes();

    expect(result.next_cursor).toBe('');
    expect(result.limit).toBe(25);
    expect(result.notes[0]).toMatchObject({
      ID: 24,
      content: 'Coffee with the fixture contact',
      contact_id: 11,
      revision: 3,
    });
    expect(result.notes[1].contact_id).toBeNull();
    expect('contact_id' in result.notes[1]).toBe(true);
  });

  test('GET /notes (empty) parses to an empty page', async () => {
    stubFetchOnce(notesListEmptyRaw);

    const result: NotesResponse = await getUnassignedNotes();

    expect(result.notes).toEqual([]);
    expect(result.next_cursor).toBe('');
  });

  test('GET /occasions/upcoming decodes into UpcomingOccasionsResponse', async () => {
    stubFetchOnce(occasionsUpcomingRaw);

    const result: UpcomingOccasionsResponse = await getUpcomingOccasions();

    expect(result.days).toBe(30);
    expect(result.occasions[0]).toMatchObject({
      contact_id: 11,
      source: 'birthday',
      label: 'Birthday',
      date: '2026-12-15',
      days_until: 6,
    });
    expect(result.occasions[1]).toMatchObject({ source: 'obligation', kind: 'card' });
  });

  test('GET /occasions/upcoming (empty) parses to an empty list', async () => {
    stubFetchOnce(occasionsUpcomingEmptyRaw);

    const result: UpcomingOccasionsResponse = await getUpcomingOccasions();

    expect(result.occasions).toEqual([]);
    expect(result.days).toBe(30);
  });

  test('GET /contact-shares/incoming decodes into ContactShareListResponse', async () => {
    stubFetchOnce(contactSharesIncomingRaw);

    const result: ContactShareListResponse = await getIncomingContactShares();

    expect(result.total).toBe(1);
    expect(result.usernames['2']).toBe('fixture-sender');
    expect(result.contact_shares[0]).toMatchObject({
      from_user_id: 2,
      to_user_id: 1,
      contact_display_name: 'Fixture Primary',
      status: 'accepted',
    });
  });

  test('GET /contact-shares/incoming (empty) parses to an empty page', async () => {
    stubFetchOnce(contactSharesIncomingEmptyRaw);

    const result: ContactShareListResponse = await getIncomingContactShares();

    expect(result.contact_shares).toEqual([]);
    expect(result.usernames).toEqual({});
    expect(result.next_cursor).toBe('');
  });

  test('GET /contact-shares/outgoing decodes into ContactShareListResponse', async () => {
    stubFetchOnce(contactSharesOutgoingRaw);

    const result: ContactShareListResponse = await getOutgoingContactShares();

    expect(result.usernames['2']).toBe('fixture-recipient');
    expect(result.contact_shares[0]).toMatchObject({
      from_user_id: 1,
      to_user_id: 2,
      status: 'pending',
      responded_at: null,
    });
  });

  test('GET /contact-shares/outgoing (empty) parses to an empty page', async () => {
    stubFetchOnce(contactSharesOutgoingEmptyRaw);

    const result: ContactShareListResponse = await getOutgoingContactShares();

    expect(result.contact_shares).toEqual([]);
    expect(result.total).toBe(0);
  });

  test('GET /admin/system-events decodes into SystemEventsResponse', async () => {
    stubFetchOnce(systemEventsListRaw);

    const result: SystemEventsResponse = await getSystemEvents();

    expect(result.total).toBe(2);
    expect(result.system_events[0]).toMatchObject({
      id: 91,
      event_type: 'job_completed',
      severity: 'info',
      component: 'scheduler',
      result: 'success',
      duration_ms: 42,
    });
    expect(typeof result.system_events[0].correlation_id).toBe('string');
    expect(result.system_events[1]).toMatchObject({
      event_type: 'notification_failed',
      severity: 'warn',
      result: 'failure',
      user_id: 1,
    });
  });

  test('GET /admin/system-events (empty) parses to an empty timeline', async () => {
    stubFetchOnce(systemEventsListEmptyRaw);

    const result: SystemEventsResponse = await getSystemEvents();

    expect(result.system_events).toEqual([]);
    expect(result.total).toBe(0);
  });

  test('GET /notifications/health decodes into NotificationHealth', async () => {
    stubFetchOnce(notificationHealthRaw);

    const result: NotificationHealth = await getNotificationHealth();

    expect(result.auto_disable_enabled).toBe(true);
    expect(result.email_bounce_handling).toBe('unavailable');
    expect(result.channels[0]).toMatchObject({
      channel: 'email',
      state: 'ok',
      enabled: true,
      devices: [],
    });
    expect(result.channels[1]).toMatchObject({
      channel: 'push',
      state: 'failing',
      consecutive_failures: 3,
    });
    expect(result.channels[1].devices[0]).toMatchObject({
      kind: 'web',
      id: 7,
      label: 'Fixture browser',
    });
  });

  test('GET /notifications/health (empty) parses to no channels', async () => {
    stubFetchOnce(notificationHealthEmptyRaw);

    const result: NotificationHealth = await getNotificationHealth();

    expect(result.channels).toEqual([]);
    expect(result.auto_disable_enabled).toBe(false);
  });

  test('GET /mcp-calls decodes into McpCallList', async () => {
    stubFetchOnce(mcpCallsListRaw);

    const result: McpCallList = await listMcpCalls();

    expect(result.limit).toBe(25);
    expect(result.next_cursor).toBe('');
    expect(result.items[0]).toMatchObject({
      id: 12,
      credential_kind: 'api_token',
      tool: 'search_contacts',
      result: 'succeeded',
      params_truncated: false,
    });
    expect(result.items[1]).toMatchObject({
      id: 13,
      credential_kind: 'session',
      result: 'refused',
      reason_code: 'not_found',
    });
    expect(result.items[1].api_token_id).toBeNull();
  });

  test('GET /mcp-calls (empty) parses to an empty page', async () => {
    stubFetchOnce(mcpCallsListEmptyRaw);

    const result: McpCallList = await listMcpCalls();

    expect(result.items).toEqual([]);
    expect(result.limit).toBe(25);
  });
});

// Issue #4411: clients ask before a save that makes phones delete contacts, and
// removed_count is the only field that shows a same-size swap removes anyone.
describe('contract fixtures: POST /users/me/carddav-sync-scope/preview', () => {
  test('previewCardDAVSyncScope keeps the removed count and the array fields', async () => {
    expect(carddavSyncScopePreviewRaw.removed_count).toBe(12);
    expect(carddavSyncScopePreviewRaw.warnings).toEqual([]);
    stubFetchOnce(carddavSyncScopePreviewRaw);

    const result = await previewCardDAVSyncScope({
      mode: 'include',
      circle_ids: carddavSyncScopePreviewRaw.circle_ids,
      default_circle_id: null,
    });

    expect(result).toEqual(carddavSyncScopePreviewRaw);
  });
});

// Issue #4460: the v1.10 responses. Every adapter below returns the body
// unmodified, so each assertion names a field a client reads.
describe('contract fixtures: v1.10 responses (#4460)', () => {
  test('GET /admin/system-status carries storage.images with every owner kind', async () => {
    stubFetchOnce(systemStatusRaw);

    const { storage, health, migration, update } = await getSystemStatus();

    expect(storage.images).toEqual({
      count: 12,
      bytes: 4194304,
      by_kind: {
        activity: { count: 3, bytes: 1048576 },
        note: { count: 2, bytes: 524288 },
        contact: { count: 7, bytes: 2621440 },
      },
    });
    expect(storage.directories[1]).toEqual({
      path: '/app/data/images',
      bytes: 4194304,
      file_count: 24,
      truncated: true,
    });
    expect(storage).toMatchObject({
      growth_7d_bytes: 104857,
      growth_30d_bytes: 1048576,
      growth_90d_bytes: 3145728,
      projected_full_at: '2028-03-15T00:00:00Z',
      usage_percent: 36,
      threshold: 'ok',
    });
    expect(health.data_integrity).toEqual({ status: 'ok' });
    expect(health.integrations.oidc).toEqual({ status: 'degraded', reason: 'unreachable' });
    expect(migration.pending).toBe(1);
    expect(update.latest).toBe('v1.10.1');
  });

  test('GET /contact-subscriptions carries sync health, conflicts and the terminal state', async () => {
    stubFetchOnce(contactSubscriptionsListRaw);

    const [healthy, moved, ...rest] = await getContactSubscriptions();

    expect(rest).toEqual([]);
    expect(healthy).toMatchObject({
      id: 4,
      has_password: true,
      last_sync_status: 'success',
      last_failure_at: null,
      last_run_duration_ms: 900,
      last_run_stats: { created: 1, updated: 2, archived: 0, skipped: 3 },
      terminal_failure_at: null,
      terminal_reason: '',
      terminal_reason_params: {},
      pending_conflicts: 2,
    });
    expect(moved).toMatchObject({
      id: 5,
      sync_enabled: false,
      last_synced_at: null,
      last_sync_status: 'error',
      consecutive_failures: 3,
      incident_first_failure_at: '2026-11-29T06:01:00Z',
      terminal_failure_at: '2026-12-01T06:01:00Z',
      terminal_reason: 'redirected',
      terminal_reason_params: { url: 'https://new.example.com/addressbooks/alice/contacts/' },
    });
  });

  test('POST /households/:id/apply-address (preview) carries outcomes and the replaced address', async () => {
    stubFetchOnce(householdApplyAddressPreviewRaw);

    const result = await applyHouseholdAddress('hh-1', { mode: 'replace_home', dry_run: true });

    expect(result.dry_run).toBe(true);
    expect(result.mode).toBe('replace_home');
    expect(result.sensitive_source).toEqual({
      triggered: true,
      member_vcard_uids: [result.members[0].member_vcard_uid],
    });
    expect(result.members.map((m) => [m.outcome, m.revision])).toEqual([
      ['unchanged', 'e-41-7'],
      ['replaced', 'e-42-3'],
      ['added', 'e-43-1'],
      ['skipped_pet', 'e-44-2'],
    ]);
    expect(result.members[1].previous_address?.full).toBe('Old Mill Lane, Springfield');
    expect(result.members[0].previous_address).toBeUndefined();
  });

  test('POST /households/:id/apply-address (applied) carries per-member results', async () => {
    stubFetchOnce(householdApplyAddressAppliedRaw);

    const result = await applyHouseholdAddress('hh-1', {});

    expect(result.dry_run).toBe(false);
    expect(result.mode).toBe('fill_empty');
    expect(result.sensitive_source).toEqual({ triggered: false, member_vcard_uids: [] });
    expect(result.members.map((m) => [m.outcome, m.reason_code])).toEqual([
      ['added', undefined],
      ['skipped_has_home', undefined],
      ['skipped_stale', undefined],
      ['failed', 'contact_not_found'],
    ]);
  });

  test('POST /households/:id/apply-address (409) maps to a sensitive-source ApiError', async () => {
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce(
          new Response(JSON.stringify(errorHouseholdAddressSensitiveSourceRaw), { status: 409 }),
        ),
    );

    const error = await applyHouseholdAddress('hh-1', {}).catch((err: unknown) => err);

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({
      status: 409,
      code: 'CONFLICT',
      reasonCode: 'household_address_sensitive_source',
      details: { member_vcard_uids: ['b3c1f6a2-5d4e-4f7a-8b9c-0d1e2f3a4b5c'] },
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
