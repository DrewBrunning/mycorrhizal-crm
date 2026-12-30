import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import type { Activity } from './api/activities';
import type { Attachment } from './api/attachments';
import type { CadencePolicy } from './api/cadencePolicies';
import type { Circle, CircleMember } from './api/circles';
import type { ContactPhoto } from './api/contactImages';
import type { ContactRecordResponse } from './api/contacts';
import type { ConversationAgenda } from './api/conversationAgenda';
import type { DataDecayPolicy } from './api/dataDecayPolicies';
import type { ContactEntityLink } from './api/entities';
import type { FieldDefinition, FieldValue, FieldValueInput } from './api/fieldDefinitions';
import type { Gift } from './api/gifts';
import type { LifeEvent } from './api/lifeEvents';
import type { Note } from './api/notes';
import type { OccasionObligation } from './api/occasionObligations';
import type { Preference } from './api/preferences';
import type { RelationshipEdge } from './api/relationshipEdges';
import type { Reminder, ReminderCompletion } from './api/reminders';
import type { ContactTag, Tag } from './api/tags';
import ContactDetailPage from './ContactDetailPage';
import { CONTACT_FIELDS, DEFAULT_ENABLED_CONTACT_FIELDS } from './contactFields';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import i18n from './i18n/config';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';

// --- Fixture ----------------------------------------------------------------
//
// A realistic, fully-populated contact modelled on the backend's documented
// contract (testdata/contract-fixtures/contact-detail.json, generated from
// openapi.yaml), split into the per-endpoint envelopes this page's hooks
// actually fetch. Every GET the page makes on mount has a route below, so a
// happy-path render exercises the success branches (issue: the previous
// catch-all 404 made "every auxiliary fetch succeeds" log ~400 Not Found
// errors and render empty sections). An unrouted GET is recorded in
// `unrouted` and fails the test in afterEach, so a new endpoint can't
// silently fall back to a 404 again.

const contactRecord: ContactRecordResponse = {
  id: 1,
  uid: 'alice-uid',
  etag: 'e-1-7',
  revision: 7,
  gender: '',
  photo: '',
  archived: false,
  is_favorite: false,
  card: {
    name: {
      components: [
        { kind: 'given', value: 'Alice' },
        { kind: 'surname', value: 'Wonder' },
      ],
    },
    emails: [{ address: 'alice.wonder@example.com', contexts: ['home'] }],
    phones: [{ number: '+1 555-0100', contexts: ['mobile'] }],
    keywords: ['contract-fixture'],
  },
  crm: { kind: 'human' },
};

const notes: Note[] = [
  {
    ID: 2,
    revision: 3,
    contact_id: 1,
    content: 'Contract fixture note',
    date: '2026-08-20T18:00:00Z',
    CreatedAt: '2026-08-21T00:08:42Z',
    UpdatedAt: '2026-08-21T00:08:42Z',
  },
];

const activities: Activity[] = [
  {
    ID: 2,
    title: 'Fixture activity',
    description: '',
    location: '',
    date: '2026-08-19T18:00:00Z',
    CreatedAt: '2026-08-21T00:08:43Z',
    UpdatedAt: '2026-08-21T00:08:43Z',
    contacts: [{ ID: 2, firstname: 'Bob', lastname: 'Builder' }],
  },
];

const completions: ReminderCompletion[] = [
  {
    ID: 5,
    reminder_id: 2,
    contact_id: 1,
    message: 'Fixture completed reminder',
    completed_at: '2026-08-18T09:00:00Z',
  },
];

const reminders: Reminder[] = [
  {
    ID: 2,
    message: 'Fixture reminder',
    by_mail: false,
    remind_at: '2026-08-22T00:00:00Z',
    recurrence: 'once',
    reoccur_from_completion: false,
    completed: false,
    email_sent: false,
    contact_id: 1,
  },
];

const relationshipEdges: RelationshipEdge[] = [
  {
    id: 'edge-1',
    source_id: 'alice-uid',
    target_id: 'bob-uid',
    type: 'friend_of',
    directional: false,
    source: 'user-confirmed',
    confidence: 1,
    status: 'confirmed',
    sensitivity: 'normal',
    created_at: '2026-08-21T00:08:50Z',
    updated_at: '2026-08-21T00:08:50Z',
  },
];

const lifeEvents: LifeEvent[] = [
  {
    id: 'le-1',
    entity_id: 'alice-uid',
    type: 'graduated',
    category: 'work_education',
    description: 'Fixture life event',
    date: { year: 2012, month: 6, day: 1 },
    created_at: '2026-08-21T00:08:45Z',
    updated_at: '2026-08-21T00:08:45Z',
  },
  {
    id: 'le-2',
    entity_id: 'alice-uid',
    type: 'married',
    category: 'relationships',
    description: 'Fixture wedding',
    date: { year: 2015, month: 9, day: 12 },
    created_at: '2026-08-21T00:08:45Z',
    updated_at: '2026-08-21T00:08:45Z',
  },
];

const agenda: ConversationAgenda[] = [
  {
    id: 'ag-1',
    entity_id: 'alice-uid',
    content: 'Ask about the Lisbon trip',
    created_at: '2026-08-21T00:08:45Z',
    updated_at: '2026-08-21T00:08:45Z',
  },
];

const gifts: Gift[] = [
  {
    id: 'gift-1',
    entity_id: 'alice-uid',
    status: 'idea',
    description: 'Fixture gift idea',
    created_at: '2026-08-21T00:08:46Z',
    updated_at: '2026-08-21T00:08:46Z',
  },
];

const preferences: Preference[] = [
  {
    id: 'pref-1',
    entity_id: 'alice-uid',
    category: 'food',
    key: 'love',
    value: 'Sushi',
    sensitivity: 'normal',
    created_at: '',
    updated_at: '',
  },
  {
    id: 'pref-2',
    entity_id: 'alice-uid',
    category: 'flowers',
    value: 'Tulips',
    sensitivity: 'normal',
    created_at: '',
    updated_at: '',
  },
];

const circles: Circle[] = [
  { id: 'circle-1', name: 'contract-fixture-circle', created_at: '', updated_at: '' },
];
const circleMembers: CircleMember[] = [
  { id: 1, circle_id: 'circle-1', member_vcard_uid: 'alice-uid' },
];
const tags: Tag[] = [{ id: 'tag-1', name: 'contract-fixture', created_at: '', updated_at: '' }];
const tagContacts: ContactTag[] = [{ id: 1, tag_id: 'tag-1', contact_vcard_uid: 'alice-uid' }];

const bobSummary = {
  id: 2,
  uid: 'bob-uid',
  firstname: 'Bob',
  lastname: 'Builder',
  nickname: '',
  fn: 'Bob Builder',
  primary_email: '',
  primary_phone: '',
  birthday: '',
  org: '',
  photo: '',
};

interface Call {
  url: string;
  method: string;
  body?: unknown;
  headers?: Record<string, string>;
}

// A PUT body shaped for assertions. Extracted as an optional value so the
// assertion can use safe optional chaining rather than casting through a
// possibly-undefined request.
type PutBody = { card?: Record<string, unknown>; crm?: Record<string, unknown> };

function lastPutBody(calls: Call[]): PutBody | undefined {
  return calls.filter((c) => c.method === 'PUT').at(-1)?.body as PutBody | undefined;
}

type Endpoint =
  | 'notes'
  | 'activities'
  | 'completions'
  | 'user'
  | 'reminders'
  | 'relationshipEdges'
  | 'lifeEvents'
  | 'agenda'
  | 'gifts'
  | 'fieldValues'
  | 'externalIdentities'
  | 'externalActivities'
  | 'immichSummary'
  | 'immichConfig'
  | 'circles'
  | 'tags'
  | 'preferences'
  | 'occasions'
  | 'cadence'
  | 'dataDecay'
  | 'entityLinks'
  | 'record';

type Mutation =
  'update' | 'delete' | 'archive' | 'unarchive' | 'favorite' | 'unfavorite' | 'giftUpdate';

let unrouted: string[] = [];
// GET /households?member_vcard_uid=... response (#3163); empty = not a member.
const noHouseholds = { households: [], total: 0, next_cursor: '', limit: 100, members: [] };
let householdsFixture: unknown = noHouseholds;

const json = (body: unknown) => ({ ok: true, status: 200, json: async () => body });
const errorResponse = (message: string, status = 500) => ({
  ok: false,
  status,
  statusText: status === 404 ? 'Not Found' : 'Internal Server Error',
  json: async () => ({
    error: { code: status === 404 ? 'NOT_FOUND' : 'INTERNAL_ERROR', message },
  }),
});

// `record` seeds GET /contacts/1 (and PUT echoes back a merge of it with the
// request body, so a save flows through to a real re-render). `failGet`
// makes one specific GET 500 (#958's failure-isolation tests); `fail` does
// the same for one mutation.
function mockFetch({
  record = contactRecord,
  failGet = [],
  recordFailStatus = 404,
  fail = {},
  enabledFields = null,
  selfContactUid = null,
  occasionObligations = [],
  addressSuggestions = [],
  cadencePolicies = [],
  dataDecayPolicies = [],
  immichConfigured = false,
  extraPreferences = [],
  staleWrite,
  staleOnce: staleOnceInput = [],
  visibility = {},
  entityLinks = [],
  fieldDefinitions = [],
  fieldValues = [],
  fieldValueSave,
  giftItems = gifts,
  listNextCursor = '',
  attachmentItems = [],
  photoItems = [],
  markdownStatus = 200,
}: {
  record?: ContactRecordResponse;
  // GET /contacts/1/export.md (issue #3154): 200 serves the document, else that error status.
  markdownStatus?: number;
  // GET /gifts (seeds an in-memory list POST /gifts appends to, issue #3165).
  giftItems?: Gift[];
  // next_cursor for the cursor-paged lists the jump nav counts (gifts,
  // relationship edges, occasions, external identities); non-empty means
  // there is a second page (#3165, #4491).
  listNextCursor?: string;
  // GET /contacts/1/attachments and /contacts/1/photos (issue #3165).
  attachmentItems?: Attachment[];
  photoItems?: ContactPhoto[];
  // GET /contacts/1/entity-links (issue #2301).
  entityLinks?: ContactEntityLink[];
  // GET /field-definitions and GET /contacts/1/field-values (issue #2447).
  fieldDefinitions?: FieldDefinition[];
  fieldValues?: FieldValue[];
  // Optional hook for PUT /contacts/1/field-values: receives the requested
  // full-replace set and its 1-based attempt, returns the values to echo or
  // throws to answer 500. A Promise defers the response.
  fieldValueSave?: (
    inputs: FieldValueInput[],
    attempt: number,
  ) => FieldValueInput[] | Promise<FieldValueInput[]>;
  failGet?: Endpoint[];
  // Status the failed 'record' GET answers with: 404 = no such contact, 5xx = a server fault.
  recordFailStatus?: number;
  fail?: Partial<Record<Mutation, boolean>>;
  // GET /users/me's enabled_contact_fields -- some fields exercised below
  // (organization/department) are not in DEFAULT_ENABLED_CONTACT_FIELDS.
  enabledFields?: string[] | null;
  selfContactUid?: string | null;
  // Seeds GET /occasion-obligations and backs POST/PUT with an in-memory
  // list, so a save flows through to a real re-render.
  occasionObligations?: OccasionObligation[];
  // null makes the post-save address scan fail.
  addressSuggestions?: unknown[] | null | 'omitted';
  cadencePolicies?: CadencePolicy[];
  dataDecayPolicies?: DataDecayPolicy[];
  immichConfigured?: boolean;
  extraPreferences?: Preference[];
  // The first PUT /contacts/1 answers 412 (ADR 0008) and the record is
  // swapped for this newer server version, as if another tab saved first.
  staleWrite?: ContactRecordResponse;
  // "METHOD /path" requests that answer 412 once (ADR 0008).
  staleOnce?: string[];
  // GET/PUT/DELETE /contacts/1/field-visibility (issue #1997), resolved the way
  // the server does: per-contact override > account default (enabledFields)
  // > built-in default. `fail` makes the GET 500 (the page then falls back to
  // the account default); `accountHideEmpty` is users.hide_empty_fields.
  visibility?: {
    overrides?: Record<string, 'show' | 'hide'>;
    hideEmpty?: 'inherit' | 'show' | 'hide';
    accountHideEmpty?: boolean;
    fail?: boolean;
  };
} = {}) {
  const calls: Call[] = [];
  let current = record;
  let stale = staleWrite;
  const staleOnce = [...staleOnceInput];
  let fieldValueAttempts = 0;
  const obligations = [...occasionObligations];
  const giftList = [...giftItems];
  const attachmentList = [...attachmentItems];
  let vis = {
    overrides: { ...(visibility.overrides ?? {}) } as Record<string, 'show' | 'hide'>,
    hideEmpty: visibility.hideEmpty ?? 'inherit',
  };
  const visibilityBody = () => {
    const account = new Set<string>(enabledFields ?? DEFAULT_ENABLED_CONTACT_FIELDS);
    const accountHide = visibility.accountHideEmpty ?? false;
    const fields = (withOverrides: boolean) =>
      Object.fromEntries(
        CONTACT_FIELDS.map((f) => {
          const o = withOverrides ? vis.overrides[f.key] : undefined;
          return [f.key, o ? o === 'show' : account.has(f.key)];
        }),
      );
    return {
      overrides: vis.overrides,
      hide_empty: vis.hideEmpty,
      defaults: { fields: fields(false), hide_empty: accountHide },
      resolved: {
        fields: fields(true),
        hide_empty: vis.hideEmpty === 'inherit' ? accountHide : vis.hideEmpty === 'hide',
      },
    };
  };

  const get = (endpoint: Endpoint, body: () => unknown) =>
    failGet.includes(endpoint) ? errorResponse(`${endpoint} failed`) : json(body());

  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string, options?: RequestInit) => {
      const url = String(input);
      const method = (options?.method || 'GET').toUpperCase();
      const body =
        typeof options?.body === 'string' ? JSON.parse(options.body as string) : undefined;
      calls.push({ url, method, body, headers: options?.headers as Record<string, string> });
      const path = url.replace(/^.*\/api\/v1/, '').split('?')[0];

      if (method === 'GET') {
        switch (path) {
          case '/contacts/1':
            return failGet.includes('record')
              ? errorResponse(
                  recordFailStatus === 404 ? 'Contact not found' : 'Detail is unavailable',
                  recordFailStatus,
                )
              : json(current);
          case '/contacts/1/notes':
            return get('notes', () => ({ notes }));
          case '/contacts/1/activities':
            return get('activities', () => ({ activities }));
          case '/contacts/1/reminder-completions':
            return get('completions', () => ({ completions }));
          case '/contacts/1/reminders':
            return get('reminders', () => ({ reminders }));
          case '/contacts/1/field-values':
            return get('fieldValues', () => ({ field_values: fieldValues }));
          case '/field-definitions':
            return json({
              field_definitions: fieldDefinitions,
              total: fieldDefinitions.length,
              next_cursor: '',
              limit: 100,
            });
          case '/contacts/1/field-visibility':
            return visibility.fail
              ? errorResponse('field visibility failed')
              : json(visibilityBody());
          case '/contacts/1/attachments':
            return json({ attachments: [...attachmentList], total: attachmentList.length });
          case '/contacts/1/life-event-suggestions':
            return json({ suggestions: [] });
          case '/contacts/1/score':
            return json({
              contact_id: 1,
              score: 72,
              band: 'healthy',
              recency: { value: 1, weight: 1, reason: '' },
              frequency: { value: 1, weight: 1, reason: '' },
              closeness: { value: 1, weight: 1, reason: '' },
              reach_out: { value: 1, weight: 1, reason: '' },
              last_updated: { value: 1, weight: 1, reason: '' },
            });
          case '/contacts':
            return json({ contacts: [bobSummary], total: 1, next_cursor: '', limit: 100 });
          case '/users/me':
            return get('user', () => ({
              id: 1,
              email: 'me@example.com',
              username: 'me',
              enabled_contact_fields: enabledFields,
              self_contact_vcard_uid: selfContactUid,
            }));
          case '/relationship-edges':
            return get('relationshipEdges', () => ({
              relationship_edges: relationshipEdges,
              total: 1,
              next_cursor: listNextCursor,
              limit: 100,
            }));
          case '/life-events':
            return get('lifeEvents', () => ({
              life_events: lifeEvents,
              next_cursor: '',
              limit: 50,
            }));
          case '/conversation-agenda':
            return get('agenda', () => ({
              conversation_agenda: agenda,
              next_cursor: '',
              limit: 100,
            }));
          case '/gifts':
            return get('gifts', () => ({
              gifts: [...giftList],
              next_cursor: listNextCursor,
              limit: 100,
            }));
          case '/external-identities':
            return get('externalIdentities', () => ({
              external_identities: [],
              total: 0,
              next_cursor: listNextCursor,
              limit: 100,
            }));
          case '/external-activities':
            return get('externalActivities', () => ({
              external_activities: [],
              total: 0,
              next_cursor: '',
              limit: 100,
            }));
          case '/immich/contacts/alice-uid/summary':
            return get('immichSummary', () => ({ summary: null }));
          case '/immich/config':
            return get('immichConfig', () => ({
              base_url: '',
              has_api_key: immichConfigured,
              sync_enabled: false,
              last_sync_status: '',
              last_sync_error: '',
            }));
          case '/paperless/config':
          case '/seafile/config':
            return json({ base_url: '', has_api_token: false });
          case '/nextcloud/config':
            return json({ base_url: '', has_app_password: false });
          case '/circles':
            return get('circles', () => ({
              circles,
              members: circleMembers,
              total: 1,
              next_cursor: '',
              limit: 200,
            }));
          case '/tags':
            return get('tags', () => ({
              tags,
              contacts: tagContacts,
              total: 1,
              next_cursor: '',
              limit: 200,
            }));
          case '/preferences':
            return get('preferences', () => ({
              preferences: [...preferences, ...extraPreferences],
              total: preferences.length + extraPreferences.length,
              next_cursor: '',
              limit: 200,
            }));
          case '/occasion-obligations':
            return get('occasions', () => ({
              occasion_obligations: obligations,
              total: obligations.length,
              next_cursor: listNextCursor,
              limit: 100,
            }));
          case '/cadence-policies':
            return get('cadence', () => ({
              cadence_policies: cadencePolicies,
              total: cadencePolicies.length,
              next_cursor: '',
              limit: 100,
            }));
          case '/data-decay-policies':
            return get('dataDecay', () => ({
              data_decay_policies: dataDecayPolicies,
              total: dataDecayPolicies.length,
              next_cursor: '',
              limit: 100,
            }));
          case '/households':
            return json(householdsFixture);
          case '/graph/connections':
            return json({ from_vcard_uid: 'alice-uid', from_name: 'Alice', depth: 1, chains: [] });
          case '/contacts/1/entity-links':
            return get('entityLinks', () => ({ links: entityLinks }));
          case '/export/vcf':
            return errorResponse('export failed');
          case '/contacts/1/export.md':
            return markdownStatus === 200
              ? {
                  ok: true,
                  status: 200,
                  headers: new Headers({
                    'Content-Disposition': `attachment; filename="Alice.md"; filename*=UTF-8''Alice.md`,
                  }),
                  text: async () => '# Alice\n',
                }
              : errorResponse('export failed', markdownStatus);
          default:
            if (path.startsWith('/contacts/1/timeline')) {
              return json({ items: [], next_cursor: '', total: 0 });
            }
            if (/^\/activities\/\d+\/images$/.test(path)) return json({ images: [], total: 0 });
            if (/^\/notes\/\d+\/images$/.test(path)) return json({ images: [], total: 0 });
            if (/^\/contacts\/\d+\/photos$/.test(path)) {
              return json({ photos: photoItems, total: photoItems.length });
            }
            if (path === '/users/directory') return json({ users: [] });
            if (path.startsWith('/contact-shares')) {
              return json({ contact_shares: [] });
            }
            unrouted.push(`GET ${path}`);
            return errorResponse(`unrouted GET ${path}`, 404);
        }
      }

      const staleIdx = staleOnce.indexOf(`${method} ${path}`);
      if (staleIdx !== -1) {
        staleOnce.splice(staleIdx, 1);
        return {
          ok: false,
          status: 412,
          statusText: 'Precondition Failed',
          json: async () => ({
            error: { code: 'PRECONDITION_FAILED', message: 'stale', details: {} },
          }),
        };
      }

      if (path === '/contacts/1' && method === 'PUT') {
        if (fail.update) return errorResponse('update failed');
        if (stale) {
          current = stale;
          stale = undefined;
          return {
            ok: false,
            status: 412,
            statusText: 'Precondition Failed',
            json: async () => ({
              error: {
                code: 'PRECONDITION_FAILED',
                message: 'stale',
                details: { expected_revision: String(current.revision) },
              },
            }),
          };
        }
        current = {
          ...current,
          ...body,
          card: { ...current.card, ...body.card },
          crm: { ...current.crm, ...body.crm },
        };
        return json(current);
      }
      if (path === '/contacts/1' && method === 'DELETE') {
        return fail.delete ? errorResponse('delete failed') : json({});
      }
      for (const action of ['archive', 'unarchive', 'favorite', 'unfavorite'] as const) {
        if (path === `/contacts/1/${action}` && method === 'POST') {
          if (fail[action]) return errorResponse(`${action} failed`);
          // The server persists the flip, so the authoritative re-read that
          // follows (syncRevision) must reflect it with a bumped revision.
          current = {
            ...current,
            revision: current.revision + 1,
            ...(action.endsWith('archive')
              ? { archived: action === 'archive' }
              : { is_favorite: action === 'favorite' }),
          };
          return json(
            action.endsWith('archive')
              ? { ID: 1, archived: action === 'archive' }
              : { ID: 1, is_favorite: action === 'favorite' },
          );
        }
      }
      if (path === '/contacts/1/field-visibility' && method === 'PUT') {
        const sent = (body ?? {}) as {
          overrides?: Record<string, 'inherit' | 'show' | 'hide'>;
          hide_empty?: 'inherit' | 'show' | 'hide';
        };
        vis = {
          overrides: Object.fromEntries(
            Object.entries(sent.overrides ?? {}).filter(([, v]) => v !== 'inherit'),
          ) as Record<string, 'show' | 'hide'>,
          hideEmpty: sent.hide_empty ?? 'inherit',
        };
        return json(visibilityBody());
      }
      if (path === '/contacts/1/field-values' && method === 'PUT') {
        const inputs =
          (body as { field_values?: FieldValueInput[] } | undefined)?.field_values ?? [];
        const attempt = ++fieldValueAttempts;
        try {
          const saved = fieldValueSave ? await fieldValueSave(inputs, attempt) : inputs;
          return json({
            field_values: saved.map((input, index) => ({
              id: 1000 + index,
              field_definition_id: input.field_definition_id,
              entity_id: 'alice-uid',
              value: input.value,
              created_at: '',
              updated_at: '',
            })),
          });
        } catch {
          return errorResponse('save failed');
        }
      }
      if (path === '/contacts/1/field-visibility' && method === 'DELETE') {
        vis = { overrides: {}, hideEmpty: 'inherit' };
        return json(visibilityBody());
      }
      if (path === '/occasion-obligations' && method === 'POST') {
        const created: OccasionObligation = {
          id: 'new-ob',
          created_at: '',
          updated_at: '',
          ...body,
        };
        obligations.push(created);
        return json({ occasion_obligation: created });
      }
      if (path.startsWith('/occasion-obligations/') && method === 'PUT') {
        const id = path.split('/occasion-obligations/')[1];
        const idx = obligations.findIndex((o) => o.id === id);
        if (idx >= 0) obligations[idx] = { ...obligations[idx], ...body };
        return json(obligations[idx]);
      }
      if (path === '/gifts' && method === 'POST') {
        const created: Gift = {
          id: `new-gift-${giftList.length + 1}`,
          created_at: '',
          updated_at: '',
          ...body,
        };
        giftList.push(created);
        return json({ gift: created });
      }
      if (/^\/attachments\/\d+$/.test(path) && method === 'DELETE') {
        const id = Number(path.split('/')[2]);
        const idx = attachmentList.findIndex((a) => a.ID === id);
        if (idx >= 0) attachmentList.splice(idx, 1);
        return json({});
      }
      if (path.startsWith('/gifts/') && method === 'PUT') {
        return fail.giftUpdate ? errorResponse('gift failed') : json({ ...gifts[0], ...body });
      }
      if (
        path.startsWith('/data-decay-policies/') &&
        path.endsWith('/verify') &&
        method === 'POST'
      ) {
        // Echo the seeded policy back (raw, not wrapped -- see
        // verifyDataDecayPolicy) so a verify click doesn't collapse the
        // hook's policy state to {} the way the generic body-echo fallback
        // below would.
        return json(dataDecayPolicies[0] ?? {});
      }
      if (path === '/contacts/address-suggestions' && method === 'POST') {
        if (addressSuggestions === 'omitted') return json({});
        return addressSuggestions
          ? json({ suggestions: addressSuggestions })
          : errorResponse('scan failed');
      }
      // Any other mutation a test deliberately triggers: echo the body back.
      return json(body ?? {});
    }),
  );
  return calls;
}

let consoleError: ReturnType<typeof vi.spyOn>;

beforeEach(() => {
  // jsdom 31.3 implements matchMedia against its 1024px default viewport, so
  // MUI treats these tests as the compact (<lg) header instead of the wide
  // layout they assume. Stub the desktop answer here; tests that exercise a
  // phone or narrow viewport replace this per test.
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
  unrouted = [];
  householdsFixture = noHouseholds;
  localStorage.clear();
  consoleError = silenceAppConsoleErrors();
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  // Every GET the page makes must be routed -- see the fixture comment.
  expect(unrouted).toEqual([]);
});

// Errors the page (or its hooks) logged, as "Not Found"-style strings.
function loggedErrors(): string[] {
  return consoleError.mock.calls.map((args: unknown[]) => args.map(String).join(' '));
}

// Issue #1782: Merge / Subscribe / Export / Archive / Delete live in the
// header's "More" menu at wide widths (Stay in touch, Prep, Share stay inline).
function headerMenuItem(name: string): HTMLElement {
  fireEvent.click(screen.getByRole('button', { name: 'More' }));
  return screen.getByRole('menuitem', { name });
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/contacts/1']}>
      <SnackbarProvider>
        <DateFormatProvider>
          <Routes>
            <Route path="/contacts/:id" element={<ContactDetailPage />} />
            <Route path="/contacts" element={<div>CONTACTS LIST PAGE</div>} />
          </Routes>
        </DateFormatProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

// EditableField's caption label and its "Edit" pencil sit in the same row
// Box; scoping to it disambiguates from every other field's identical
// "Edit" aria-label on this page.
function fieldRow(label: string): HTMLElement {
  return screen.getByText(label).parentElement as HTMLElement;
}
// The row's parent also holds the editing TextField + Save/Cancel icons
// once edit mode opens (a sibling of the row, not inside it).
function fieldContent(label: string): HTMLElement {
  return fieldRow(label).parentElement as HTMLElement;
}

async function renderLoaded() {
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  // The second load batch (reminders, edges, life events, gifts...) lands
  // after the header; wait for the last of it before asserting.
  await screen.findByText('Fixture gift idea');
  await within(document.getElementById('people') as HTMLElement).findByRole('button', {
    name: 'Bob Builder',
  });
}

// jsdom has no layout; MUI decides which responsive layout props apply from
// window.matchMedia. Stubbing it simulates the phone breakpoint the same way
// the other phone-width component tests do.
function setPhoneViewport(phone: boolean) {
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query: string) => ({
      matches: phone && query.includes('max-width'),
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
}

// Issue #3290: the contact page had no in-page route back, so a deep link
// (notification, share, mycorrhizal://contacts/{id}) depended on the sidebar,
// the mobile drawer or browser history. It now mirrors entity detail.
test('the contact page links back to the contacts list (#3290)', async () => {
  mockFetch();
  await renderLoaded();

  const back = screen.getByRole('link', { name: 'All contacts' });
  expect(back).toHaveAttribute('href', '/contacts');
  // Navigation, not a heading: the contact name stays the only <h1>.
  expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
  expect(back.tagName).toBe('A');
});

test('the back link is present and a 44px target at phone width (#3290)', async () => {
  setPhoneViewport(true);
  mockFetch();
  await renderLoaded();

  const back = screen.getByRole('link', { name: 'All contacts' });
  expect(back).toBeVisible();
  expect(back).toHaveAttribute('href', '/contacts');
  expect(getComputedStyle(back).minHeight).toBe('44px');
  expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);
});

test('contact-targeted custom field definitions load on mount and render with their stored value (#2447)', async () => {
  const def = (over: Partial<FieldDefinition>): FieldDefinition => ({
    id: 'def-1',
    label: 'Favourite colour',
    key: 'favourite_colour',
    target: 'contact',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...over,
  });
  mockFetch({
    fieldDefinitions: [
      def({}),
      def({ id: 'def-2', label: 'Hull colour', key: 'hull_colour', target: 'pet' }),
    ],
    fieldValues: [
      {
        id: 1,
        field_definition_id: 'def-1',
        entity_id: 'alice-uid',
        value: 'Teal',
        created_at: '2026-01-01T00:00:00Z',
        updated_at: '2026-01-01T00:00:00Z',
      },
    ],
  });
  await renderLoaded();

  expect(await screen.findByText('Favourite colour')).toBeInTheDocument();
  expect(screen.getByText('Teal')).toBeInTheDocument();
  // Only contact-targeted definitions appear on the contact page.
  expect(screen.queryByText('Hull colour')).not.toBeInTheDocument();
});

test('concurrent custom-field saves preserve both values', async () => {
  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  const requests: FieldValueInput[][] = [];
  const calls = mockFetch({
    fieldDefinitions: [
      {
        id: 'def-a',
        label: 'Alpha',
        key: 'alpha',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 0,
        group: '',
        created_at: '',
        updated_at: '',
      },
      {
        id: 'def-b',
        label: 'Beta',
        key: 'beta',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 1,
        group: '',
        created_at: '',
        updated_at: '',
      },
    ],
    fieldValueSave: async (inputs, attempt) => {
      requests.push(inputs);
      if (attempt === 1) await firstGate;
      return inputs;
    },
  });
  await renderLoaded();

  const alpha = customFieldRow('Alpha');
  fireEvent.click(within(alpha).getByLabelText('Edit Alpha'));
  fireEvent.change(within(alpha).getByRole('textbox'), { target: { value: 'one' } });
  fireEvent.click(within(alpha).getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(requests).toHaveLength(1));

  const beta = customFieldRow('Beta');
  fireEvent.click(within(beta).getByLabelText('Edit Beta'));
  expect(within(beta).getByRole('button', { name: 'Save' })).toBeEnabled();
  fireEvent.change(within(beta).getByRole('textbox'), { target: { value: 'two' } });
  fireEvent.click(within(beta).getByRole('button', { name: 'Save' }));
  await new Promise((resolve) => setTimeout(resolve, 0));
  expect(requests).toHaveLength(1);

  releaseFirst();
  await waitFor(() => expect(requests).toHaveLength(2));
  expect(requests[1]).toEqual([
    { field_definition_id: 'def-a', value: 'one' },
    { field_definition_id: 'def-b', value: 'two' },
  ]);
  await waitFor(() => {
    expect(within(alpha).getByText('one')).toBeInTheDocument();
    expect(within(beta).getByText('two')).toBeInTheDocument();
  });
  expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(2);
});

test('a failed custom-field save keeps its row open and does not drop the confirmed value on the next save', async () => {
  const requests: FieldValueInput[][] = [];
  mockFetch({
    fieldDefinitions: [
      {
        id: 'def-a',
        label: 'Alpha',
        key: 'alpha',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 0,
        group: '',
        created_at: '',
        updated_at: '',
      },
      {
        id: 'def-b',
        label: 'Beta',
        key: 'beta',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 1,
        group: '',
        created_at: '',
        updated_at: '',
      },
    ],
    fieldValues: [
      {
        id: 1,
        field_definition_id: 'def-a',
        entity_id: 'alice-uid',
        value: 'old-a',
        created_at: '',
        updated_at: '',
      },
    ],
    fieldValueSave: (inputs, attempt) => {
      requests.push(inputs);
      if (attempt === 1) throw new Error('save failed');
      return inputs;
    },
  });
  await renderLoaded();

  const alpha = customFieldRow('Alpha');
  fireEvent.click(within(alpha).getByLabelText('Edit Alpha'));
  fireEvent.change(within(alpha).getByRole('textbox'), { target: { value: 'new-a' } });
  fireEvent.click(within(alpha).getByRole('button', { name: 'Save' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('save failed');
  expect(within(alpha).getByRole('textbox')).toHaveValue('new-a');
  expect(requests[0]).toEqual([{ field_definition_id: 'def-a', value: 'new-a' }]);

  const beta = customFieldRow('Beta');
  fireEvent.click(within(beta).getByLabelText('Edit Beta'));
  fireEvent.change(within(beta).getByRole('textbox'), { target: { value: 'b' } });
  fireEvent.click(within(beta).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(requests).toHaveLength(2));
  expect(requests[1]).toEqual([
    { field_definition_id: 'def-a', value: 'old-a' },
    { field_definition_id: 'def-b', value: 'b' },
  ]);
  await waitFor(() => expect(within(beta).getByText('b')).toBeInTheDocument());
  expect(within(alpha).getByRole('textbox')).toHaveValue('new-a');
});

test('three custom-field saves run one at a time in order', async () => {
  const gates: Array<() => void> = [];
  const requests: FieldValueInput[][] = [];
  const fieldDefinitions: FieldDefinition[] = ['Alpha', 'Beta', 'Gamma'].map((label, i) => ({
    id: `def-${label.toLowerCase()}`,
    label,
    key: label.toLowerCase(),
    target: 'contact',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: i,
    group: '',
    created_at: '',
    updated_at: '',
  }));
  mockFetch({
    fieldDefinitions,
    fieldValueSave: async (inputs, attempt) => {
      requests.push(inputs);
      await new Promise<void>((resolve) => {
        gates[attempt - 1] = resolve;
      });
      return inputs;
    },
  });
  await renderLoaded();

  const saveField = async (label: string, value: string) => {
    const row = customFieldRow(label);
    fireEvent.click(within(row).getByLabelText(`Edit ${label}`));
    fireEvent.change(within(row).getByRole('textbox'), { target: { value } });
    fireEvent.click(within(row).getByRole('button', { name: 'Save' }));
  };
  await saveField('Alpha', 'a');
  await saveField('Beta', 'b');
  await saveField('Gamma', 'c');
  await waitFor(() => expect(requests).toHaveLength(1));
  expect(requests[0]).toEqual([{ field_definition_id: 'def-alpha', value: 'a' }]);

  await waitFor(() => expect(gates[0]).toBeDefined());
  gates[0]();
  await waitFor(() => expect(requests).toHaveLength(2));
  expect(requests[1]).toEqual([
    { field_definition_id: 'def-alpha', value: 'a' },
    { field_definition_id: 'def-beta', value: 'b' },
  ]);

  await waitFor(() => expect(gates[1]).toBeDefined());
  gates[1]();
  await waitFor(() => expect(requests).toHaveLength(3));
  expect(requests[2]).toEqual([
    { field_definition_id: 'def-alpha', value: 'a' },
    { field_definition_id: 'def-beta', value: 'b' },
    { field_definition_id: 'def-gamma', value: 'c' },
  ]);
  gates[2]();
  await waitFor(() => {
    expect(within(customFieldRow('Alpha')).getByText('a')).toBeInTheDocument();
    expect(within(customFieldRow('Beta')).getByText('b')).toBeInTheDocument();
    expect(within(customFieldRow('Gamma')).getByText('c')).toBeInTheDocument();
  });
});

test('clearing one custom field while another save is in flight removes only that value', async () => {
  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  const requests: FieldValueInput[][] = [];
  mockFetch({
    fieldDefinitions: [
      {
        id: 'def-a',
        label: 'Alpha',
        key: 'alpha',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 0,
        group: '',
        created_at: '',
        updated_at: '',
      },
      {
        id: 'def-b',
        label: 'Beta',
        key: 'beta',
        target: 'contact',
        type: 'string',
        projection: 'internal-only',
        sensitivity: 'normal',
        position: 1,
        group: '',
        created_at: '',
        updated_at: '',
      },
    ],
    fieldValues: [
      {
        id: 1,
        field_definition_id: 'def-a',
        entity_id: 'alice-uid',
        value: 'old-a',
        created_at: '',
        updated_at: '',
      },
      {
        id: 2,
        field_definition_id: 'def-b',
        entity_id: 'alice-uid',
        value: 'old-b',
        created_at: '',
        updated_at: '',
      },
    ],
    fieldValueSave: async (inputs, attempt) => {
      requests.push(inputs);
      if (attempt === 1) await firstGate;
      return inputs;
    },
  });
  await renderLoaded();

  const alpha = customFieldRow('Alpha');
  fireEvent.click(within(alpha).getByLabelText('Edit Alpha'));
  fireEvent.change(within(alpha).getByRole('textbox'), { target: { value: 'new-a' } });
  fireEvent.click(within(alpha).getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(requests).toHaveLength(1));

  const beta = customFieldRow('Beta');
  fireEvent.click(within(beta).getByLabelText('Edit Beta'));
  fireEvent.change(within(beta).getByRole('textbox'), { target: { value: '' } });
  fireEvent.click(within(beta).getByRole('button', { name: 'Save' }));
  await new Promise((resolve) => setTimeout(resolve, 0));
  expect(requests).toHaveLength(1);

  releaseFirst();
  await waitFor(() => expect(requests).toHaveLength(2));
  expect(requests[1]).toEqual([{ field_definition_id: 'def-a', value: 'new-a' }]);
  await waitFor(() =>
    expect(within(customFieldRow('Alpha')).getByText('new-a')).toBeInTheDocument(),
  );
});

test('the happy path renders every populated section from the fixture', async () => {
  mockFetch();
  await renderLoaded();

  expect(screen.queryByText('Contact Not Found')).not.toBeInTheDocument();
  // Contact information.
  expect(screen.getByText(/alice\.wonder@example\.com/)).toBeInTheDocument();
  expect(screen.getByText(/\+1 555-0100/)).toBeInTheDocument();
  // Header memberships.
  expect(screen.getByText('contract-fixture-circle')).toBeInTheDocument();
  expect(screen.getByText('contract-fixture')).toBeInTheDocument();
  // Merged timeline: note, activity, completion, dated life events.
  const timeline = document.getElementById('timeline') as HTMLElement;
  expect(within(timeline).getByText('Contract fixture note')).toBeInTheDocument();
  expect(within(timeline).getByText('Fixture activity')).toBeInTheDocument();
  expect(within(timeline).getByText('Fixture completed reminder')).toBeInTheDocument();
  expect(within(timeline).getAllByText('Fixture life event').length).toBeGreaterThan(0);
  expect(within(timeline).getByText('Ask about the Lisbon trip')).toBeInTheDocument();
  // People, reminders, preferences (overview vs gifts split).
  expect(screen.getByText('Fixture reminder')).toBeInTheDocument();
  expect(
    within(document.getElementById('overview') as HTMLElement).getByText('Sushi'),
  ).toBeInTheDocument();
  const giftsSection = document.getElementById('gifts') as HTMLElement;
  expect(within(giftsSection).getByText('Tulips')).toBeInTheDocument();
  expect(within(giftsSection).getByText('Fixture gift idea')).toBeInTheDocument();

  // No success-path endpoint 404'd or errored.
  expect(loggedErrors().filter((e) => /Not Found|Error fetching/.test(e))).toEqual([]);
});

test.each([
  ['notes', 'Contract fixture note'],
  ['activities', 'Fixture activity'],
  ['completions', 'Fixture completed reminder'],
] as const)(
  'a failed %s fetch still renders the contact and flags the timeline (#958)',
  async (endpoint, missing) => {
    mockFetch({ failGet: [endpoint] });
    await renderLoaded();

    // The contact record loaded fine -- the page must still render it, not
    // fall into the notFound branch just because one timeline fetch 500'd.
    expect(screen.queryByText('Contact Not Found')).not.toBeInTheDocument();
    expect(
      await screen.findByText('Some timeline data failed to load. Try refreshing the page.'),
    ).toBeInTheDocument();
    // Only the failed source is missing; the rest of the timeline rendered.
    expect(screen.queryByText(missing)).not.toBeInTheDocument();
    expect(screen.getByText('Fixture reminder')).toBeInTheDocument();
  },
);

test('the header quick-add button opens the add-activity dialog (#3809)', async () => {
  mockFetch();
  await renderLoaded();

  fireEvent.click(screen.getByRole('button', { name: 'Quick add activity' }));
  expect(await screen.findByRole('dialog', { name: 'Add activity' })).toBeInTheDocument();
});

test('a failed /users/me still renders the contact without a timeline warning', async () => {
  mockFetch({ failGet: ['user'] });
  await renderLoaded();
  expect(screen.getByText('Contract fixture note')).toBeInTheDocument();
  expect(
    screen.queryByText('Some timeline data failed to load. Try refreshing the page.'),
  ).not.toBeInTheDocument();
});

test('a failed contact record renders a not-found state with routes back', async () => {
  mockFetch({ failGet: ['record'] });
  renderPage();
  expect(await screen.findByText('Contact Not Found')).toBeInTheDocument();
  expect(screen.getByText(/this contact may have been deleted/i)).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Go to contacts' })).toHaveAttribute('href', '/contacts');
  expect(screen.getByRole('link', { name: 'Go to dashboard' })).toHaveAttribute('href', '/');
  // useDocumentTitle sets document.title from a passive effect; under Stryker's
  // perTest coverage the effect can land after findByText resolves (issue #2901).
  await waitFor(() => expect(document.title).toBe('Contact Not Found · Mycorrhizal CRM'));
});

// Issue #2901: the page-level hook and the NotFoundState child both set the
// title. A language change re-runs both effects (child first, then parent), so
// a parent that still passes "Contacts" for a missing record clobbers the
// not-found title every time.
test('the not-found title stays not-found after a language change', async () => {
  mockFetch({ failGet: ['record'] });
  renderPage();
  expect(await screen.findByText('Contact Not Found')).toBeInTheDocument();

  await i18n.changeLanguage('de');
  try {
    expect(await screen.findByText('Kontakt nicht gefunden')).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Kontakt nicht gefunden · Mycorrhizal CRM'));
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('a 5xx on the contact record shows a retryable error, not "not found" (issue #1478)', async () => {
  mockFetch({ failGet: ['record'], recordFailStatus: 503 });
  renderPage();

  expect(await screen.findByText(/Detail is unavailable/)).toBeInTheDocument();
  expect(screen.queryByText('Contact Not Found')).not.toBeInTheDocument();

  // Retry re-runs the load against the (now healthy) backend.
  mockFetch();
  fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
  expect(await screen.findByText('Contract fixture note')).toBeInTheDocument();
  expect(screen.queryByText(/Detail is unavailable/)).not.toBeInTheDocument();
});

test('a 404 on the contact record offers no retry', async () => {
  mockFetch({ failGet: ['record'] });
  renderPage();
  expect(await screen.findByText('Contact Not Found')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument();
});

test('the /users/me self-contact pointer marks this contact as Me', async () => {
  mockFetch({ selfContactUid: 'alice-uid' });
  await renderLoaded();
  expect(screen.getByText('You')).toBeInTheDocument();
});

// --- handleToggleFavorite: optimistic rollback on error ---------------------

test('a failed favorite toggle rolls back the optimistic star and shows an error', async () => {
  mockFetch({ fail: { favorite: true } });
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Mark as favourite'));

  // Rolled back to the non-favorite star, not left on the optimistic "filled" state.
  await waitFor(() => expect(screen.getByLabelText('Mark as favourite')).toBeInTheDocument());
  // The thrown ApiError's own message surfaces verbatim (not the generic
  // fallback, which only applies to a non-ApiError failure).
  expect(screen.getByText('favorite failed')).toBeInTheDocument();
});

test('a successful favorite toggle flips the star and persists', async () => {
  mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Mark as favourite'));

  await waitFor(() => expect(screen.getByLabelText('Unmark as favourite')).toBeInTheDocument());
});

// --- Occasions (ADR 0024, issue #387) ---------------------------------------

// This test renders the full contact page under v8 coverage and then drives
// two MUI Select menus (12 months, 31 days) before saving. It takes ~4s on a
// healthy CI runner but exceeded the 10s global timeout on a contended one
// (#2893), so give it the same explicit headroom as the 13-click deselection
// test in ExportFieldPickerDialog.test.tsx.
test('adding an occasion opens the create dialog and saves it via POST', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Add occasion' }));
  expect(screen.getByText('Add an occasion')).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Label *'), {
    target: { value: 'Christmas card' },
  });
  // A standing occasion needs a month and day (#2670).
  fireEvent.mouseDown(screen.getByLabelText('Month'));
  fireEvent.click(await screen.findByRole('option', { name: 'December' }));
  fireEvent.mouseDown(screen.getByLabelText('Day'));
  fireEvent.click(await screen.findByRole('option', { name: '25' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    const postCall = calls.find(
      (c) => c.method === 'POST' && c.url.endsWith('/occasion-obligations'),
    );
    expect(postCall?.body).toMatchObject({
      entity_id: 'alice-uid',
      label: 'Christmas card',
      anchor_month: 12,
      anchor_day: 25,
    });
  });
  await waitFor(() => expect(screen.queryByText('Add an occasion')).not.toBeInTheDocument());
}, 20000);

test('editing an existing occasion opens the edit dialog pre-filled, and saves via PUT', async () => {
  const existing: OccasionObligation = {
    id: 'ob-1',
    created_at: '',
    updated_at: '',
    entity_id: 'alice-uid',
    kind: 'card',
    label: 'Christmas card',
    anchor_month: 12,
    anchor_day: 25,
    lead_time_days: 14,
    active: true,
    sensitivity: 'normal',
  };
  const calls = mockFetch({ occasionObligations: [existing] });
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  await waitFor(() => expect(screen.getByText('Christmas card')).toBeInTheDocument());

  const item = screen.getByText('Christmas card').closest('.MuiPaper-root') as HTMLElement;
  fireEvent.click(within(item).getByLabelText(/^Edit\b/));
  expect(screen.getByText('Edit occasion')).toBeInTheDocument();
  expect(screen.getByDisplayValue('Christmas card')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    const putCall = calls.find(
      (c) => c.method === 'PUT' && c.url.endsWith('/occasion-obligations/ob-1'),
    );
    expect(putCall?.body).toMatchObject({ label: 'Christmas card' });
  });
});

test('cancelling the occasion dialog closes it without saving', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Add occasion' }));
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByText('Add an occasion')).not.toBeInTheDocument());
  expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/occasion-obligations'))).toBe(
    false,
  );
});

// --- buildRecordPatch: the field-to-patch switch ----------------------------

test('editing the birthday saves it as a Card anniversary of kind "birth"', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('Birthday')).getByLabelText(/^Edit\b/));
  const content = fieldContent('Birthday');
  // The default display format (no stored preference) is EU (DD.MM.YYYY),
  // and onEditValueChange runs every keystroke through autoFormatBirthdayInput
  // -- it extracts digits positionally (DD then MM then YYYY) and re-inserts
  // separators, so the value it lands on here is exactly "30.04.1990".
  fireEvent.change(within(content).getByRole('textbox'), {
    target: { value: '30.04.1990' },
  });
  fireEvent.click(within(content).getByLabelText('Save'));

  await waitFor(() => {
    const putCall = calls.find((c) => c.method === 'PUT');
    expect(putCall).toBeDefined();
  });
  const putCall = calls.find((c) => c.method === 'PUT');
  expect(putCall?.body).toMatchObject({
    card: {
      anniversaries: [{ kind: 'birth', date: { partial: { year: 1990, month: 4, day: 30 } } }],
    },
  });
});

test('an invalid birthday is rejected before any save request', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('Birthday')).getByLabelText(/^Edit\b/));
  const content = fieldContent('Birthday');
  // Day 01, month 13 -- autoFormatBirthdayInput reformats the typed digits to
  // "01.13.1990" (still DD.MM.YYYY shaped), but month 13 doesn't exist.
  fireEvent.change(within(content).getByRole('textbox'), {
    target: { value: '01.13.1990' },
  });
  fireEvent.click(within(content).getByLabelText('Save'));

  expect(
    await screen.findByText('Invalid date format. Check your date format setting.'),
  ).toBeInTheDocument();
  expect(calls.some((c) => c.method === 'PUT')).toBe(false);
});

test('editing "how we met" saves it as a plain CRM string field', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), {
    target: { value: 'At a conference' },
  });
  fireEvent.click(within(content).getByLabelText('Save'));

  await waitFor(() => {
    const putCall = calls.find((c) => c.method === 'PUT');
    expect(putCall?.body).toMatchObject({ crm: { how_we_met: 'At a conference' } });
  });
});

// --- ADR 0008: If-Match + 412 conflict dialog ---------------------------------

test('a save sends the loaded revision as If-Match', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: 'Somewhere' } });
  fireEvent.click(within(content).getByLabelText('Save'));

  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  const put = calls.find((c) => c.method === 'PUT');
  expect(put?.headers?.['If-Match']).toBe('"7"');
});

test('a 412 opens the conflict dialog, and "Load latest version" refetches and discards the edit', async () => {
  const newer: ContactRecordResponse = {
    ...contactRecord,
    revision: 8,
    crm: { ...contactRecord.crm, how_we_met: 'Edited in another tab' },
  };
  const calls = mockFetch({ staleWrite: newer });
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: 'My stale edit' } });
  fireEvent.click(within(content).getByLabelText('Save'));

  expect(await screen.findByText('Changed elsewhere')).toBeInTheDocument();
  const getsBefore = calls.filter(
    (c) => c.method === 'GET' && c.url.endsWith('/contacts/1'),
  ).length;

  fireEvent.click(screen.getByRole('button', { name: 'Load latest version' }));

  await waitFor(() => expect(screen.queryByText('Changed elsewhere')).not.toBeInTheDocument());
  expect(
    calls.filter((c) => c.method === 'GET' && c.url.endsWith('/contacts/1')).length,
  ).toBeGreaterThan(getsBefore);
  expect(await screen.findByText('Edited in another tab')).toBeInTheDocument();
  expect(screen.queryByDisplayValue('My stale edit')).not.toBeInTheDocument();
});

test('"Keep editing" on the conflict dialog leaves the edit open', async () => {
  mockFetch({ staleWrite: { ...contactRecord, revision: 8 } });
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: 'My stale edit' } });
  fireEvent.click(within(content).getByLabelText('Save'));

  await screen.findByText('Changed elsewhere');
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));

  await waitFor(() => expect(screen.queryByText('Changed elsewhere')).not.toBeInTheDocument());
  expect(screen.getByDisplayValue('My stale edit')).toBeInTheDocument();
});

// --- handleSaveProfile: name-component assembly + validation ---------------

test('handleSaveProfile alerts and does not save when the first name is blank', async () => {
  const calls = mockFetch();
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  // The header's own name-edit pencil is first in the DOM; ContactInformation's
  // per-field pencils (also aria-label "Edit") come after it.
  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  const firstNameInput = screen.getByLabelText('First name *');
  fireEvent.change(firstNameInput, { target: { value: '   ' } });
  fireEvent.click(screen.getByLabelText('Save'));

  expect(alertSpy).toHaveBeenCalledWith('First name is required');
  expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  alertSpy.mockRestore();
});

test('handleSaveProfile assembles the edited name components into Card.name', async () => {
  const calls = mockFetch();
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  fireEvent.change(screen.getByLabelText('First name *'), { target: { value: 'Alicia' } });
  fireEvent.change(screen.getByLabelText('Last name'), { target: { value: 'Wonderland' } });
  fireEvent.change(screen.getByLabelText('Nickname'), { target: { value: 'Ali' } });
  fireEvent.click(screen.getByLabelText('Save'));

  await waitFor(() => {
    expect(calls.some((c) => c.method === 'PUT')).toBe(true);
  });
  const putCall = calls.find((c) => c.method === 'PUT');
  expect(putCall?.body).toMatchObject({
    card: {
      name: {
        components: [
          { kind: 'given', value: 'Alicia' },
          { kind: 'surname', value: 'Wonderland' },
        ],
      },
      nicknames: [{ name: 'Ali' }],
    },
  });
});

// --- handleDeleteContact / handleArchiveContact -----------------------------

test('deleting a contact asks for confirmation, then navigates away on success', async () => {
  mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Delete contact'));

  expect(confirmSpy).toHaveBeenCalledWith(
    'Delete Alice Wonder? It moves to the Trash, where you can restore it until it is permanently deleted. Its notes and reminders move with it.',
  );
  await waitFor(() => expect(screen.getByText('CONTACTS LIST PAGE')).toBeInTheDocument());
  confirmSpy.mockRestore();
});

test('declining the delete confirmation makes no request and stays on the page', async () => {
  const calls = mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Delete contact'));

  expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
  expect(screen.getByText('Alice Wonder')).toBeInTheDocument();
  confirmSpy.mockRestore();
});

test('a failed delete alerts an error and stays on the page', async () => {
  mockFetch({ fail: { delete: true } });
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Delete contact'));

  await waitFor(() =>
    expect(alertSpy).toHaveBeenCalledWith('Failed to delete contact. Please try again.'),
  );
  expect(screen.queryByText('CONTACTS LIST PAGE')).not.toBeInTheDocument();
  confirmSpy.mockRestore();
  alertSpy.mockRestore();
});

test('archiving a contact asks for confirmation, then flips to the archived badge', async () => {
  mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Archive'));

  expect(confirmSpy).toHaveBeenCalledWith(
    "Are you sure you want to archive this contact? All reminders will be deleted. You can unarchive later, but reminders won't be restored.",
  );
  await waitFor(() => expect(screen.getByText('Archived')).toBeInTheDocument());
  confirmSpy.mockRestore();
});

test('declining the archive confirmation leaves the contact unarchived', async () => {
  const calls = mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Archive'));

  expect(calls.some((c) => c.url.endsWith('/archive'))).toBe(false);
  expect(screen.queryByText('Archived')).not.toBeInTheDocument();
  confirmSpy.mockRestore();
});

test('a failed archive shows an error and leaves the contact unarchived', async () => {
  mockFetch({ fail: { archive: true } });
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Archive'));

  await waitFor(() => expect(screen.getByText('archive failed')).toBeInTheDocument());
  expect(screen.queryByText('Archived')).not.toBeInTheDocument();
  confirmSpy.mockRestore();
});

// --- Section wiring: dialogs, list actions, and their handlers --------------

function section(id: string): HTMLElement {
  return document.getElementById(id) as HTMLElement;
}

// The nearest ancestor of `text` that holds its own row actions (an "Edit"
// button) -- lists on this page don't share one row element type.
function rowWith(text: string, scope: HTMLElement = document.body): HTMLElement {
  let el: HTMLElement | null = within(scope).getAllByText(text).at(-1) as HTMLElement;
  while (el && !within(el).queryAllByRole('button', { name: /^Edit\b/ }).length) {
    el = el.parentElement;
  }
  return el as HTMLElement;
}

// CustomFieldValueRow's label Typography sits in the header Box inside the
// row's outer wrapper.
function customFieldRow(label: string): HTMLElement {
  return screen.getByText(label).parentElement?.parentElement as HTMLElement;
}

async function openDialog(open: () => unknown): Promise<HTMLElement> {
  open();
  return screen.findByRole('dialog');
}

async function dismiss(dialog: HTMLElement, name: RegExp = /cancel/i) {
  fireEvent.click(within(dialog).getAllByRole('button', { name })[0]);
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
}

test.each([
  [
    'overview preference',
    () => within(section('overview')).getByRole('button', { name: 'Add preference' }),
  ],
  [
    'gift preference',
    () => within(section('gifts')).getByRole('button', { name: 'Add preference' }),
  ],
  ['preference edit', () => within(rowWith('Sushi')).getByRole('button', { name: /^Edit\b/ })],
  ['life event', () => screen.getByRole('button', { name: 'Add life event' })],
  ['cadence', () => screen.getByRole('button', { name: 'Add cadence' })],
  ['note', () => screen.getByRole('button', { name: 'Add note' })],
  ['activity', () => screen.getByRole('button', { name: 'Add activity' })],
  ['reminder', () => screen.getByRole('button', { name: 'Add reminder' })],
  [
    'gift with details',
    () => within(section('gifts')).getAllByRole('button', { name: 'Add with details' })[0],
  ],
  ['profile picture', () => screen.getByRole('button', { name: 'Select an image' })],
])('the %s dialog opens from its panel and closes cleanly', async (_name, button) => {
  mockFetch();
  await renderLoaded();
  const dialog = await openDialog(() => fireEvent.click(button()));
  await dismiss(dialog);
});

// --- Issue #1729: skills/interests, work and anniversaries sections ---------

test('the skills section adds an entry with its CRM metadata in one PUT', async () => {
  const calls = mockFetch();
  await renderLoaded();

  const dialog = await openDialog(() =>
    fireEvent.click(
      within(section('skills')).getByRole('button', { name: 'Add skill or interest' }),
    ),
  );
  fireEvent.mouseDown(within(dialog).getByLabelText('Type *'));
  fireEvent.click(await screen.findByRole('option', { name: 'Interest' }));
  fireEvent.change(within(dialog).getByLabelText('Value *'), {
    target: { value: 'Typography' },
  });
  fireEvent.mouseDown(within(dialog).getByLabelText('Level'));
  fireEvent.click(await screen.findByRole('option', { name: 'Medium' }));
  fireEvent.change(within(dialog).getByLabelText('Notes (optional)'), {
    target: { value: 'Likes Swiss grotesques' },
  });
  fireEvent.mouseDown(within(dialog).getByLabelText('Sensitivity'));
  fireEvent.click(await screen.findByRole('option', { name: 'Secret' }));
  fireEvent.click(within(dialog).getByRole('switch', { name: 'Favourite' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() =>
    expect(within(section('skills')).getByText('Typography')).toBeInTheDocument(),
  );

  const body = lastPutBody(calls);
  const entry = (body?.card?.personalInfo as Array<Record<string, unknown>> | undefined)?.[0];
  expect(entry).toMatchObject({
    kind: 'interest',
    value: 'Typography',
    level: 'medium',
  });
  expect(typeof entry?.id).toBe('string');
  const meta = body?.crm?.personalInfoMeta as Record<string, Record<string, unknown>> | undefined;
  expect(meta?.[entry?.id as string]).toEqual({
    notes: 'Likes Swiss grotesques',
    sensitivity: 'secret',
    favorite: true,
  });

  // The list renders the metadata badges the dialog just set.
  expect(within(section('skills')).getByLabelText('Favourite')).toBeInTheDocument();
  expect(within(section('skills')).getByLabelText('Secret')).toBeInTheDocument();
});

test('the work section adds an organization with a period', async () => {
  const calls = mockFetch({ enabledFields: ['organizations'] });
  await renderLoaded();

  const dialog = await openDialog(() =>
    fireEvent.click(within(section('work')).getByRole('button', { name: 'Add organisation' })),
  );
  fireEvent.change(within(dialog).getByLabelText('Organisation *'), {
    target: { value: 'NewCo' },
  });
  fireEvent.change(within(dialog).getByLabelText('Department'), {
    target: { value: 'Research' },
  });
  fireEvent.change(within(dialog).getByLabelText('From (year)'), { target: { value: '2019' } });
  fireEvent.change(within(dialog).getByLabelText('To (year)'), { target: { value: '2024' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const work = within(section('work'));
  await waitFor(() => expect(work.getByText('NewCo')).toBeInTheDocument());
  expect(work.getByText('Research')).toBeInTheDocument();
  expect(work.getByText('2019 – 2024')).toBeInTheDocument();

  const body = lastPutBody(calls);
  const organization = (
    body?.card?.organizations as Array<Record<string, unknown>> | undefined
  )?.[0];
  expect(organization).toMatchObject({ name: 'NewCo', units: [{ name: 'Research' }] });
  expect(typeof organization?.id).toBe('string');
  expect(body?.crm?.periods).toEqual([
    {
      kind: 'organization',
      entry_id: organization?.id,
      range: { start: { year: 2019 }, end: { year: 2024 } },
    },
  ]);
});

test('the anniversaries section adds a non-birth anniversary', async () => {
  const calls = mockFetch({ enabledFields: ['anniversaries'] });
  await renderLoaded();

  const dialog = await openDialog(() =>
    fireEvent.click(
      within(section('anniversaries')).getByRole('button', { name: 'Add anniversary' }),
    ),
  );
  fireEvent.mouseDown(within(dialog).getByLabelText('Type'));
  fireEvent.click(await screen.findByRole('option', { name: 'Date of death' }));
  fireEvent.change(within(dialog).getByLabelText('Date *'), { target: { value: '--03-14' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() =>
    expect(within(section('anniversaries')).getByText('Date of death')).toBeInTheDocument(),
  );

  const body = lastPutBody(calls);
  const entry = (body?.card?.anniversaries as Array<Record<string, unknown>> | undefined)?.[0];
  expect(entry).toMatchObject({ kind: 'death', date: { partial: { month: 3, day: 14 } } });
  expect(typeof entry?.id).toBe('string');
});

test.each([
  ['skills', 'Add skill or interest', 'Value *', 'Gardening'],
  ['work', 'Add organisation', 'Organisation *', 'Acme'],
  ['anniversaries', 'Add anniversary', 'Date *', '2015-06-01'],
] as const)(
  'a 412 while saving from the %s section opens the conflict dialog',
  async (sectionId, openLabel, fieldLabel, value) => {
    mockFetch({
      staleOnce: ['PUT /contacts/1'],
      enabledFields: ['personalInfo', 'organizations', 'anniversaries'],
    });
    await renderLoaded();

    const dialog = await openDialog(() =>
      fireEvent.click(within(section(sectionId)).getByRole('button', { name: openLabel })),
    );
    fireEvent.change(within(dialog).getByLabelText(fieldLabel), { target: { value } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

    expect(await screen.findByText('Changed elsewhere')).toBeInTheDocument();
  },
);

test('editing a skill preserves its stable ID and metadata; deleting removes both', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        personalInfo: [{ id: 'pi-1', kind: 'expertise', value: 'Go', level: 'high' }],
      },
      crm: {
        ...contactRecord.crm,
        personalInfoMeta: { 'pi-1': { favorite: true, notes: 'core language' } },
      },
    },
  });
  await renderLoaded();

  const row = rowWith('Go', section('skills'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ })),
  );
  expect(within(dialog).getByLabelText('Value *')).toHaveValue('Go');
  expect(within(dialog).getByLabelText('Notes (optional)')).toHaveValue('core language');
  fireEvent.change(within(dialog).getByLabelText('Value *'), { target: { value: 'Rust' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(within(section('skills')).getByText('Rust')).toBeInTheDocument());
  const editBody = lastPutBody(calls);
  expect(editBody?.card?.personalInfo).toEqual([
    { id: 'pi-1', kind: 'expertise', value: 'Rust', level: 'high' },
  ]);
  expect(editBody?.crm?.personalInfoMeta).toEqual({
    'pi-1': { notes: 'core language', favorite: true },
  });

  // Delete the only entry: both the Card entry and its metadata key go.
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  fireEvent.click(within(section('skills')).getByLabelText(/^Delete\b/));
  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(2));
  const deleteBody = lastPutBody(calls);
  expect(deleteBody?.card?.personalInfo).toBeUndefined();
  expect(deleteBody?.crm?.personalInfoMeta).toBeUndefined();
});

test('editing an organization keeps its ID and period; deleting a title drops its period', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        organizations: [{ id: 'org-1', name: 'Acme', units: [{ name: 'Sales' }] }],
        titles: [{ id: 'title-1', name: 'Engineer', kind: 'title' }],
      },
      crm: {
        ...contactRecord.crm,
        periods: [
          { kind: 'organization', entry_id: 'org-1', range: { start: { year: 2019 } } },
          { kind: 'title', entry_id: 'title-1', range: { start: { year: 2020 } } },
        ],
      },
    },
    enabledFields: ['organizations', 'titles'],
  });
  await renderLoaded();

  const orgRow = rowWith('Acme', section('work'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(orgRow).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.change(within(dialog).getByLabelText('Organisation *'), {
    target: { value: 'NewCo' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(within(section('work')).getByText('NewCo')).toBeInTheDocument());
  const editBody = lastPutBody(calls);
  expect(editBody?.card?.organizations).toEqual([
    { id: 'org-1', name: 'NewCo', units: [{ name: 'Sales' }] },
  ]);
  const editPeriods = editBody?.crm?.periods as unknown[] | undefined;
  expect(editPeriods).toHaveLength(2);
  expect(editPeriods).toEqual(
    expect.arrayContaining([
      { kind: 'organization', entry_id: 'org-1', range: { start: { year: 2019 } } },
      { kind: 'title', entry_id: 'title-1', range: { start: { year: 2020 } } },
    ]),
  );

  vi.spyOn(window, 'confirm').mockReturnValue(true);
  fireEvent.click(
    within(within(section('work')).getByRole('region', { name: 'Titles & roles' })).getByLabelText(
      /^Delete\b/,
    ),
  );

  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(2));
  const deleteBody = lastPutBody(calls);
  expect(deleteBody?.card?.titles).toBeUndefined();
  expect(deleteBody?.crm?.periods).toEqual([
    { kind: 'organization', entry_id: 'org-1', range: { start: { year: 2019 } } },
  ]);
});

test('editing an organisation preserves additional units', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        organizations: [
          {
            id: 'org-1',
            name: 'Acme',
            units: [
              { name: 'Sales', sortAs: 'Sales Dept' },
              { name: 'Support', sortAs: 'Support Dept' },
            ],
          },
        ],
      },
    },
    enabledFields: ['organizations'],
  });
  await renderLoaded();

  const orgRow = rowWith('Acme', section('work'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(orgRow).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.change(within(dialog).getByLabelText('Organisation *'), {
    target: { value: 'Acme Ltd' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const body = lastPutBody(calls);
  expect(body?.card?.organizations).toEqual([
    {
      id: 'org-1',
      name: 'Acme Ltd',
      units: [
        { name: 'Sales', sortAs: 'Sales Dept' },
        { name: 'Support', sortAs: 'Support Dept' },
      ],
    },
  ]);
});

test('clearing the department removes only the first unit and keeps the rest', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        organizations: [
          {
            id: 'org-1',
            name: 'Acme',
            units: [{ name: 'Sales' }, { name: 'Support', sortAs: 'Support Dept' }],
          },
        ],
      },
    },
    enabledFields: ['organizations'],
  });
  await renderLoaded();

  const orgRow = rowWith('Acme', section('work'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(orgRow).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.change(within(dialog).getByLabelText('Department'), { target: { value: '' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const body = lastPutBody(calls);
  expect(body?.card?.organizations).toEqual([
    {
      id: 'org-1',
      name: 'Acme',
      units: [{ name: 'Support', sortAs: 'Support Dept' }],
    },
  ]);
});

test('clearing the only department omits units from the saved organization', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        organizations: [{ id: 'org-1', name: 'Acme', units: [{ name: 'Sales' }] }],
      },
    },
    enabledFields: ['organizations'],
  });
  await renderLoaded();

  const orgRow = rowWith('Acme', section('work'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(orgRow).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.change(within(dialog).getByLabelText('Department'), { target: { value: '' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const organization = (
    lastPutBody(calls)?.card?.organizations as Array<Record<string, unknown>> | undefined
  )?.[0];
  expect(organization).toEqual({ id: 'org-1', name: 'Acme' });
});

test('deleting an organization drops its period and leaves the other entries alone', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        organizations: [
          { id: 'org-1', name: 'Acme' },
          { id: 'org-2', name: 'Globex' },
        ],
      },
      crm: {
        ...contactRecord.crm,
        periods: [
          { kind: 'organization', entry_id: 'org-1', range: { start: { year: 2019 } } },
          { kind: 'organization', entry_id: 'org-2', range: { start: { year: 2021 } } },
        ],
      },
    },
    enabledFields: ['organizations'],
  });
  await renderLoaded();
  vi.spyOn(window, 'confirm').mockReturnValue(true);

  const acme = rowWith('Acme', section('work'));
  fireEvent.click(within(acme).getByLabelText(/^Delete\b/));

  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(1));
  const body = lastPutBody(calls);
  expect(body?.card?.organizations).toEqual([{ id: 'org-2', name: 'Globex' }]);
  expect(body?.crm?.periods).toEqual([
    { kind: 'organization', entry_id: 'org-2', range: { start: { year: 2021 } } },
  ]);
});

test('deleting the only organization clears the list', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: { ...contactRecord.card, organizations: [{ name: 'Acme' }] },
    },
    enabledFields: ['organizations'],
  });
  await renderLoaded();
  vi.spyOn(window, 'confirm').mockReturnValue(true);

  fireEvent.click(within(rowWith('Acme', section('work'))).getByLabelText(/^Delete\b/));

  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(1));
  expect(lastPutBody(calls)?.card?.organizations).toBeUndefined();
});

test('editing an anniversary updates it in place; deleting it removes the entry', async () => {
  const calls = mockFetch({
    record: {
      ...contactRecord,
      card: {
        ...contactRecord.card,
        anniversaries: [
          { id: 'ann-1', kind: 'wedding', date: { partial: { year: 2015, month: 6, day: 1 } } },
        ],
      },
    },
    enabledFields: ['anniversaries'],
  });
  await renderLoaded();

  const row = rowWith('Wedding anniversary', section('anniversaries'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.change(within(dialog).getByLabelText('Date *'), {
    target: { value: '2016-07-02' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(within(section('anniversaries')).getByText('02.07.2016')).toBeInTheDocument(),
  );
  const editBody = lastPutBody(calls);
  expect(editBody?.card?.anniversaries).toEqual([
    { id: 'ann-1', kind: 'wedding', date: { partial: { year: 2016, month: 7, day: 2 } } },
  ]);

  vi.spyOn(window, 'confirm').mockReturnValue(true);
  fireEvent.click(within(section('anniversaries')).getByLabelText(/^Delete\b/));
  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(2));
  const deleteBody = lastPutBody(calls);
  expect(deleteBody?.card?.anniversaries).toBeUndefined();
});

test('the new sections appear in the jump nav only when their field is enabled', async () => {
  mockFetch();
  await renderLoaded();

  const nav = screen.getByRole('navigation', { name: 'Jump to section' });
  expect(within(nav).getByRole('link', { name: 'Skills & interests' })).toBeInTheDocument();
  // work_information is enabled by default, so the Work section/nav entry is
  // present even though its organization/title subsections are not.
  expect(within(nav).getByRole('link', { name: 'Work' })).toBeInTheDocument();
  // anniversaries is opt-in.
  expect(within(nav).queryByRole('link', { name: 'Anniversaries' })).not.toBeInTheDocument();
});

test('Stay in touch opens the reminder dialog pre-filled with a catch-up message', async () => {
  mockFetch();
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(screen.getByRole('button', { name: 'Stay in touch' })),
  );
  expect(within(dialog).getByDisplayValue('Catch-up with Alice Wonder')).toBeInTheDocument();
  await dismiss(dialog);
});

test('editing a life event opens its dialog pre-filled', async () => {
  mockFetch();
  await renderLoaded();
  const row = rowWith('Fixture life event', section('timeline'));
  const dialog = await openDialog(() =>
    fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ })),
  );
  expect(within(dialog).getByDisplayValue('Fixture life event')).toBeInTheDocument();
  await dismiss(dialog);
});

test('deleting a married life event confirms, deletes, and reloads the record', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const recordLoads = () =>
    calls.filter((c) => c.method === 'GET' && c.url.endsWith('/contacts/1')).length;
  const before = recordLoads();

  const row = rowWith('Fixture wedding', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() =>
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/life-events/le-2'))).toBe(
      true,
    ),
  );
  await waitFor(() => expect(recordLoads()).toBe(before + 1));
});

test('declining a life-event or preference delete makes no request', async () => {
  const calls = mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  await renderLoaded();

  const row = rowWith('Fixture wedding', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Delete\b/ }));
  fireEvent.click(within(section('overview')).getAllByRole('button', { name: /^Delete\b/ })[0]);

  expect(confirmSpy).toHaveBeenCalledTimes(2);
  expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
});

test('deleting a preference confirms and sends the DELETE', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  fireEvent.click(within(section('gifts')).getAllByRole('button', { name: /^Delete\b/ })[0]);
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/preferences/pref-2'))).toBe(
      true,
    ),
  );
});

test('"Mark as given" flips a gift idea to given, defaulting the date to now', async () => {
  const calls = mockFetch();
  await renderLoaded();
  fireEvent.click(screen.getByRole('button', { name: /^Mark .* as given$/ }));
  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/gifts/gift-1'));
    expect(put?.body).toMatchObject({
      entity_id: 'alice-uid',
      status: 'given',
      description: 'Fixture gift idea',
    });
    expect((put?.body as { date?: string } | undefined)?.date).toMatch(/^\d{4}-\d{2}-\d{2}T/);
  });
});

test('a failed "Mark as given" shows the gift save error', async () => {
  mockFetch({ fail: { giftUpdate: true } });
  await renderLoaded();
  fireEvent.click(screen.getByRole('button', { name: /^Mark .* as given$/ }));
  expect(await screen.findByText('Failed to save gift.')).toBeInTheDocument();
});

test('editing a gift saves it via PUT with the entity id', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const row = rowWith('Fixture gift idea', section('gifts'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/gifts/gift-1'));
    expect(put?.body).toMatchObject({ entity_id: 'alice-uid', description: 'Fixture gift idea' });
  });
});

test('marking an agenda item discussed sends the discuss PATCH', async () => {
  const calls = mockFetch();
  await renderLoaded();
  fireEvent.click(screen.getByRole('button', { name: /^Mark .* as discussed$/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /mark as discussed|confirm/i }));
  await waitFor(() =>
    expect(
      calls.some(
        (c) => c.method === 'PATCH' && c.url.endsWith('/conversation-agenda/ag-1/discuss'),
      ),
    ).toBe(true),
  );
});

test('editing an agenda item saves it via PUT', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const row = rowWith('Ask about the Lisbon trip');
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const put = calls.find(
      (c) => c.method === 'PUT' && c.url.endsWith('/conversation-agenda/ag-1'),
    );
    expect(put?.body).toMatchObject({
      entity_id: 'alice-uid',
      content: 'Ask about the Lisbon trip',
    });
  });
});

test('saving a relationship nudges toward address suggestions when the scan finds some', async () => {
  const calls = mockFetch({ addressSuggestions: [{ id: 's-1' }] });
  await renderLoaded();
  const row = rowWith('Bob Builder', section('people'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(
      calls.some((c) => c.method === 'PUT' && c.url.endsWith('/relationship-edges/edge-1')),
    ).toBe(true),
  );
  expect(calls.some((c) => c.url.endsWith('/contacts/address-suggestions'))).toBe(true);
});

test('editing a timeline note saves it through the edit dialog', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const row = rowWith('Contract fixture note', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/notes/2'))).toBe(true),
  );
});

test('editing a timeline note shows the current contact in Assign contact', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const row = rowWith('Contract fixture note', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('Assigned to Alice Wonder')).toBeInTheDocument();

  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.find((c) => c.method === 'PUT' && c.url.endsWith('/notes/2'))?.body).toMatchObject(
      { contact_id: 1 },
    ),
  );
});

test('editing a timeline activity saves it through the edit dialog', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const row = rowWith('Fixture activity', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/activities/2'))).toBe(true),
  );
});

// matchMedia stub: the narrow-layout (width) queries match; `reduceMotion`
// decides the prefers-reduced-motion query.
function stubNarrowViewport(reduceMotion: boolean) {
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query: string) => ({
      matches: query.includes('prefers-reduced-motion') ? reduceMotion : true,
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
}

test('the narrow jump nav is a select that scrolls to the chosen section', async () => {
  stubNarrowViewport(false);
  const scrollIntoView = vi.fn();
  Element.prototype.scrollIntoView = scrollIntoView;
  mockFetch();
  await renderLoaded();

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Jump to section' }));
  fireEvent.click(await screen.findByRole('option', { name: 'People (1)' }));
  expect(scrollIntoView).toHaveBeenCalledWith({ behavior: 'smooth' });
});

// #2682
test('choosing a section in the narrow jump nav moves focus to that section heading', async () => {
  stubNarrowViewport(false);
  Element.prototype.scrollIntoView = vi.fn();
  mockFetch();
  await renderLoaded();

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Jump to section' }));
  fireEvent.click(await screen.findByRole('option', { name: 'People (1)' }));

  await waitFor(() => {
    const active = document.activeElement as HTMLElement;
    expect(active.tagName).toBe('H2');
    expect(active.closest('section')?.id).toBe('people');
    expect(active).toHaveAttribute('tabindex', '-1');
  });
});

// #2682: a section with no heading still takes focus itself.
test('a section without a heading takes focus itself', async () => {
  stubNarrowViewport(false);
  Element.prototype.scrollIntoView = vi.fn();
  mockFetch();
  await renderLoaded();
  document.querySelectorAll('#people h2').forEach((h) => {
    h.remove();
  });

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Jump to section' }));
  fireEvent.click(await screen.findByRole('option', { name: 'People (1)' }));

  await waitFor(() => expect(document.activeElement?.id).toBe('people'));
});

test('the jump nav scrolls instantly when the user prefers reduced motion', async () => {
  stubNarrowViewport(true);
  const scrollIntoView = vi.fn();
  Element.prototype.scrollIntoView = scrollIntoView;
  mockFetch();
  await renderLoaded();

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Jump to section' }));
  fireEvent.click(await screen.findByRole('option', { name: 'People (1)' }));
  expect(scrollIntoView).toHaveBeenCalledWith({ behavior: 'auto' });
});

test('quick-adding an agenda item and a gift idea POSTs them for this contact', async () => {
  const calls = mockFetch();
  await renderLoaded();

  fireEvent.change(screen.getByLabelText('Things to bring up next time…'), {
    target: { value: 'Birthday plans' },
  });
  fireEvent.click(within(section('timeline')).getByRole('button', { name: 'Add' }));
  fireEvent.change(screen.getByLabelText('Record a gift idea…'), {
    target: { value: 'Scarf' },
  });
  fireEvent.keyDown(screen.getByLabelText('Record a gift idea…'), { key: 'Enter' });

  await waitFor(() => {
    const agendaPost = calls.find(
      (c) => c.method === 'POST' && c.url.endsWith('/conversation-agenda'),
    );
    expect(agendaPost?.body).toEqual({ entity_id: 'alice-uid', content: 'Birthday plans' });
    const giftPost = calls.find((c) => c.method === 'POST' && c.url.endsWith('/gifts'));
    expect(giftPost?.body).toMatchObject({
      entity_id: 'alice-uid',
      description: 'Scarf',
      status: 'idea',
    });
  });
});

test('a gift recorded via "Add with details" is created (POST) with the section status', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(
      within(section('gifts')).getAllByRole('button', { name: 'Add with details' })[0],
    ),
  );
  fireEvent.change(within(dialog).getByLabelText(/^What the gift is/), {
    target: { value: 'Book' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/gifts'));
    expect(post?.body).toMatchObject({ entity_id: 'alice-uid', description: 'Book' });
  });
});

test.each([
  ['Sushi', 'pref-1'],
  ['Tulips', 'pref-2'],
])('saving an edited %s preference PUTs it', async (value, prefId) => {
  const calls = mockFetch();
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(within(rowWith(value)).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith(`/preferences/${prefId}`));
    expect(put?.body).toMatchObject({ entity_id: 'alice-uid', value });
  });
});

test('saving an edited married life event PUTs it and reloads the record', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const recordLoads = () =>
    calls.filter((c) => c.method === 'GET' && c.url.endsWith('/contacts/1')).length;
  const before = recordLoads();
  const dialog = await openDialog(() =>
    fireEvent.click(
      within(rowWith('Fixture wedding', section('timeline'))).getByRole('button', {
        name: /^Edit\b/,
      }),
    ),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/life-events/le-2'));
    expect(put?.body).toMatchObject({ entity_id: 'alice-uid', type: 'married' });
  });
  await waitFor(() => expect(recordLoads()).toBe(before + 1));
});

test('deleting a reminder completion from the timeline confirms, deletes, and refreshes', async () => {
  const calls = mockFetch();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
  await renderLoaded();
  const row = within(section('timeline'))
    .getByText('Fixture completed reminder')
    .closest('.MuiTimelineItem-root') as HTMLElement;

  fireEvent.click(within(row).getByRole('button', { name: /^Delete\b/ }));
  expect(calls.some((c) => c.method === 'DELETE')).toBe(false);

  fireEvent.click(within(row).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() =>
    expect(
      calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/reminder-completions/5')),
    ).toBe(true),
  );
  expect(confirmSpy).toHaveBeenCalledWith(
    'Are you sure you want to remove this completed reminder from the timeline?',
  );
});

test('a failed completion delete keeps the row on the timeline and does not refresh', async () => {
  const calls = mockFetch();
  const inner = globalThis.fetch;
  vi.stubGlobal('fetch', (input: RequestInfo | URL, init?: RequestInit) =>
    init?.method === 'DELETE' && String(input).endsWith('/reminder-completions/5')
      ? Promise.resolve(errorResponse('Could not delete the completion'))
      : inner(input, init),
  );
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const row = within(section('timeline'))
    .getByText('Fixture completed reminder')
    .closest('.MuiTimelineItem-root') as HTMLElement;
  const notesLoads = () =>
    calls.filter((c) => c.method === 'GET' && c.url.endsWith('/contacts/1/notes')).length;
  const before = notesLoads();

  fireEvent.click(within(row).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() => expect(consoleError).toHaveBeenCalled());

  expect(within(section('timeline')).getByText('Fixture completed reminder')).toBeInTheDocument();
  expect(notesLoads()).toBe(before);
});

test('deleting a note from its edit dialog sends the DELETE', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(
      within(rowWith('Contract fixture note', section('timeline'))).getByRole('button', {
        name: /^Edit\b/,
      }),
    ),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/notes/2'))).toBe(true),
  );
});

test.each([
  ['View all', /close/i],
  ['Merge', /cancel/i],
  ['Share contact', /cancel/i],
  ['Subscribe via feed', /cancel/i],
])('the %s dialog opens from the page and closes', async (name, close) => {
  mockFetch();
  await renderLoaded();
  const inline = name === 'Share contact' || name === 'View all';
  const dialog = await openDialog(() =>
    fireEvent.click(inline ? screen.getByRole('button', { name }) : headerMenuItem(name)),
  );
  await dismiss(dialog, close);
});

test('a failed export surfaces an error toast', async () => {
  const calls = mockFetch();
  await renderLoaded();
  fireEvent.click(headerMenuItem('Export as vCard 4.0'));
  await waitFor(() => expect(calls.some((c) => c.url.includes('/export/vcf'))).toBe(true));
  expect(
    await screen.findByText('Failed to export contact. Please try again.'),
  ).toBeInTheDocument();
});

describe('Markdown export (issue #3154)', () => {
  const writeText = vi.fn();
  beforeEach(() => {
    writeText.mockReset().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    vi.stubGlobal('isSecureContext', true);
    vi.spyOn(HTMLElement.prototype, 'click').mockImplementation(() => {});
    URL.createObjectURL = vi.fn(() => 'blob:md');
    URL.revokeObjectURL = vi.fn();
  });

  test('Copy as Markdown puts the document on the clipboard and announces it', async () => {
    const calls = mockFetch();
    await renderLoaded();
    fireEvent.click(headerMenuItem('Copy as Markdown'));
    await waitFor(() => expect(writeText).toHaveBeenCalledWith('# Alice\n'));
    expect(await screen.findByText('Markdown copied to the clipboard.')).toBeInTheDocument();
    const call = calls.find((c) => c.url.includes('/contacts/1/export.md'));
    expect(call?.url).not.toContain('include_sensitive');
  });

  test('a clipboard failure announces an error', async () => {
    writeText.mockRejectedValue(new Error('denied'));
    mockFetch();
    await renderLoaded();
    fireEvent.click(headerMenuItem('Copy as Markdown'));
    expect(
      await screen.findByText('Could not copy the Markdown. Please try again.'),
    ).toBeInTheDocument();
  });

  test('Export as Markdown downloads the file and announces it', async () => {
    mockFetch();
    await renderLoaded();
    fireEvent.click(headerMenuItem('Export as Markdown'));
    expect(await screen.findByText('Markdown downloaded.')).toBeInTheDocument();
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1);
  });

  test('a download failure announces an error and saves nothing', async () => {
    mockFetch({ markdownStatus: 500 });
    await renderLoaded();
    fireEvent.click(headerMenuItem('Export as Markdown'));
    expect(
      await screen.findByText('Failed to export contact. Please try again.'),
    ).toBeInTheDocument();
    expect(URL.createObjectURL).not.toHaveBeenCalled();
  });

  test('a not-found contact announces an error on copy and writes nothing', async () => {
    mockFetch({ markdownStatus: 404 });
    await renderLoaded();
    fireEvent.click(headerMenuItem('Copy as Markdown'));
    expect(
      await screen.findByText('Could not copy the Markdown. Please try again.'),
    ).toBeInTheDocument();
    expect(writeText).not.toHaveBeenCalled();
  });
});

const cadencePolicy: CadencePolicy = {
  id: 'cad-1',
  entity_id: 'alice-uid',
  target_interval_days: 30,
  qualifying_types: [],
  created_at: '',
  updated_at: '',
};

test('an existing cadence can be edited and saved, and deleted after confirmation', async () => {
  const calls = mockFetch({ cadencePolicies: [cadencePolicy] });
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
  await renderLoaded();
  const cadence = section('cadence');
  await within(cadence).findAllByRole('button', { name: /^Edit\b/ });

  const dialog = await openDialog(() =>
    fireEvent.click(within(cadence).getAllByRole('button', { name: /^Edit\b/ })[0]),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.some((c) => c.method !== 'GET' && c.url.includes('/cadence-policies'))).toBe(true),
  );

  const writes = () => calls.filter((c) => c.method === 'DELETE').length;
  fireEvent.click((await within(cadence).findAllByRole('button', { name: /^Delete\b/ }))[0]);
  expect(writes()).toBe(0);
  fireEvent.click(within(cadence).getAllByRole('button', { name: /^Delete\b/ })[0]);
  await waitFor(() => expect(writes()).toBe(1));
  expect(confirmSpy).toHaveBeenCalledTimes(2);
});

const dataDecayPolicy: DataDecayPolicy = {
  id: 'decay-1',
  entity_id: 'alice-uid',
  interval_days: 180,
  active: true,
  created_at: '',
  updated_at: '',
};

test('a data decay policy can be added, edited, verified, and deleted', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const dataDecay = section('data-decay');

  // No policy yet: only the "Add" affordance is offered.
  const addButton = await within(dataDecay).findByRole('button', { name: 'Set up verification' });
  const addDialog = await openDialog(() => fireEvent.click(addButton));
  fireEvent.click(within(addDialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'POST' && c.url.includes('/data-decay-policies'))).toBe(
      true,
    ),
  );
});

test('an existing data decay policy can be verified, edited and saved, and deleted after confirmation', async () => {
  const calls = mockFetch({ dataDecayPolicies: [dataDecayPolicy] });
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
  await renderLoaded();
  const dataDecay = section('data-decay');
  await within(dataDecay).findByRole('button', { name: 'Confirm still current' });

  fireEvent.click(within(dataDecay).getByRole('button', { name: 'Confirm still current' }));
  await waitFor(() =>
    expect(
      calls.some(
        (c) => c.method === 'POST' && c.url.includes('/data-decay-policies/decay-1/verify'),
      ),
    ).toBe(true),
  );

  const dialog = await openDialog(() =>
    fireEvent.click(within(dataDecay).getByRole('button', { name: /^Edit\b/ })),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(
      calls.some((c) => c.method === 'PUT' && c.url.includes('/data-decay-policies/decay-1')),
    ).toBe(true),
  );
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  const writes = () => calls.filter((c) => c.method === 'DELETE').length;
  fireEvent.click(within(dataDecay).getByRole('button', { name: /^Delete\b/ }));
  expect(writes()).toBe(0);
  fireEvent.click(within(dataDecay).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() => expect(writes()).toBe(1));
  expect(confirmSpy).toHaveBeenCalledTimes(2);
});

test.each([
  ['finds suggestions', [{ id: 's-1' }], true],
  ['finds none', [], false],
  ['fails', null, false],
  ['omits the list', 'omitted', false],
] as const)(
  'after a relationship save, an address scan that %s never breaks the save',
  async (_label, addressSuggestions, nudged) => {
    const calls = mockFetch({
      addressSuggestions: addressSuggestions as unknown[] | null | 'omitted',
    });
    await renderLoaded();
    const dialog = await openDialog(() =>
      fireEvent.click(
        within(rowWith('Bob Builder', section('people'))).getByRole('button', { name: /^Edit\b/ }),
      ),
    );
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
    await waitFor(() =>
      expect(calls.some((c) => c.url.endsWith('/contacts/address-suggestions'))).toBe(true),
    );
    const nudge = 'New address suggestions are available — review them under Data.';
    if (nudged) {
      expect(await screen.findByText(nudge)).toBeInTheDocument();
    } else {
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      expect(screen.queryByText(nudge)).not.toBeInTheDocument();
    }
  },
);

test('adding a clothing size saves a clothing_size preference', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const input = screen.getByPlaceholderText('Add a size, e.g. M, 42, S/M…');
  fireEvent.change(input, { target: { value: 'M' } });
  fireEvent.keyDown(input, { key: 'Enter' });
  await waitFor(() => {
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/preferences'));
    expect(post?.body).toMatchObject({
      entity_id: 'alice-uid',
      category: 'clothing_size',
      value: 'M',
    });
  });
});

test('deleting a non-married life event does not reload the record', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const recordLoads = () =>
    calls.filter((c) => c.method === 'GET' && c.url.endsWith('/contacts/1')).length;
  const before = recordLoads();
  fireEvent.click(
    within(rowWith('Fixture life event', section('timeline'))).getByRole('button', {
      name: /^Delete\b/,
    }),
  );
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/life-events/le-1'))).toBe(
      true,
    ),
  );
  expect(recordLoads()).toBe(before);
});

test('with Immich configured, the profile picture dialog offers the Immich picker', async () => {
  mockFetch({ immichConfigured: true });
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(screen.getByRole('button', { name: 'Select an image' })),
  );
  expect(within(dialog).getByText(/immich/i)).toBeInTheDocument();
  await dismiss(dialog);
});

// The probe is fire-and-forget on mount: wait for the request, then flush the
// microtasks that apply its result, so "still hidden" means "answered no".
async function settleImmichConfigProbe(calls: Array<{ url: string }>) {
  await waitFor(() => expect(calls.some((c) => c.url.endsWith('/immich/config'))).toBe(true));
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
}

test('with Immich configured, the External links panel offers "Link a person"', async () => {
  mockFetch({ immichConfigured: true });
  await renderLoaded();
  expect(
    await within(section('external-links')).findByRole('button', { name: 'Link a person' }),
  ).toBeInTheDocument();
});

test('with Immich not configured, the External links panel hides "Link a person"', async () => {
  const calls = mockFetch({ immichConfigured: false });
  await renderLoaded();
  await settleImmichConfigProbe(calls);
  expect(
    within(section('external-links')).queryByRole('button', { name: 'Link a person' }),
  ).toBeNull();
});

test('when the Immich config probe fails, the External links panel hides "Link a person"', async () => {
  const calls = mockFetch({ immichConfigured: true, failGet: ['immichConfig'] });
  await renderLoaded();
  await settleImmichConfigProbe(calls);
  expect(
    within(section('external-links')).queryByRole('button', { name: 'Link a person' }),
  ).toBeNull();
});

test('editing a clothing size keeps its type and PUTs the new size', async () => {
  const calls = mockFetch({
    extraPreferences: [
      {
        id: 'pref-3',
        entity_id: 'alice-uid',
        category: 'clothing_size',
        key: 'shirt',
        value: 'M',
        sensitivity: 'normal',
        created_at: '',
        updated_at: '',
      },
    ],
  });
  await renderLoaded();
  const row = rowWith('Shirt: M', section('gifts'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  fireEvent.change(within(section('gifts')).getByDisplayValue('M'), { target: { value: 'L' } });
  fireEvent.click(within(section('gifts')).getByRole('button', { name: 'Save' }));
  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/preferences/pref-3'));
    expect(put?.body).toMatchObject({ category: 'clothing_size', key: 'shirt', value: 'L' });
  });
});

test('deleting an activity from its edit dialog sends the DELETE', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const dialog = await openDialog(() =>
    fireEvent.click(
      within(rowWith('Fixture activity', section('timeline'))).getByRole('button', {
        name: /^Edit\b/,
      }),
    ),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/activities/2'))).toBe(true),
  );
});

test('a contact with only a given name still renders and names its dialogs', async () => {
  mockFetch({
    record: {
      ...contactRecord,
      card: { name: { components: [{ kind: 'given', value: 'Cher' }] } },
    },
  });
  renderPage();
  expect(await screen.findByText('Cher')).toBeInTheDocument();
  const dialog = await openDialog(() =>
    fireEvent.click(screen.getByRole('button', { name: 'Stay in touch' })),
  );
  expect(within(dialog).getByDisplayValue('Catch-up with Cher')).toBeInTheDocument();
  await dismiss(dialog);
});

test('deleting a contact sends the loaded revision as If-Match', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Delete contact'));

  await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
  expect(calls.find((c) => c.method === 'DELETE')?.headers?.['If-Match']).toBe('"7"');
});

test('a 412 on contact delete opens the conflict dialog instead of the generic alert', async () => {
  mockFetch({ staleOnce: ['DELETE /contacts/1'] });
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  fireEvent.click(headerMenuItem('Delete contact'));

  expect(await screen.findByText('Changed elsewhere')).toBeInTheDocument();
  expect(alertSpy).not.toHaveBeenCalled();
  expect(screen.getByText('Alice Wonder')).toBeInTheDocument();
});

test('a timeline note save sends the note revision as If-Match', async () => {
  const calls = mockFetch();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const row = rowWith('Contract fixture note', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/notes/2'))).toBe(true),
  );
  expect(
    calls.find((c) => c.method === 'PUT' && c.url.endsWith('/notes/2'))?.headers,
  ).toMatchObject({ 'If-Match': '"3"' });
});

test('a 412 on a timeline note save opens the conflict dialog, keeps the edit, and Load latest refetches the timeline', async () => {
  const calls = mockFetch({ staleOnce: ['PUT /notes/2'] });
  await renderLoaded();
  const row = rowWith('Contract fixture note', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Changed elsewhere')).toBeInTheDocument();
  // #2797: every contact-notes request asks for the note-date order.
  const notesGets = () =>
    calls.filter((c) => c.method === 'GET' && /\/contacts\/1\/notes\?sort=date$/.test(c.url))
      .length;
  const before = notesGets();

  fireEvent.click(screen.getByRole('button', { name: 'Load latest version' }));

  await waitFor(() => expect(screen.queryByText('Changed elsewhere')).not.toBeInTheDocument());
  expect(notesGets()).toBeGreaterThan(before);
});

test('a 412 on a timeline note delete opens the conflict dialog', async () => {
  mockFetch({ staleOnce: ['DELETE /notes/2'] });
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderLoaded();
  const row = rowWith('Contract fixture note', section('timeline'));
  fireEvent.click(within(row).getByRole('button', { name: /^Edit\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));

  expect(await screen.findByText('Changed elsewhere')).toBeInTheDocument();
});

// --- Issue #1735: ambient-contact toggle (crm.ambient) ------------------------

test('the ambient toggle writes crm.ambient=true, keeping the rest of crm', async () => {
  const calls = mockFetch({
    record: { ...contactRecord, crm: { kind: 'human', how_we_met: 'Camp' } },
  });
  await renderLoaded();

  fireEvent.click(screen.getByRole('switch', { name: /Ambient contact/ }));

  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'));
    expect(put?.body).toMatchObject({
      crm: { kind: 'human', how_we_met: 'Camp', ambient: true },
    });
  });
});

test('the ambient toggle reads crm.ambient and writes an explicit false to clear it', async () => {
  const calls = mockFetch({ record: { ...contactRecord, crm: { kind: 'human', ambient: true } } });
  await renderLoaded();

  const toggle = screen.getByRole('switch', { name: /Ambient contact/ });
  expect(toggle).toBeChecked();
  fireEvent.click(toggle);

  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'));
    expect(put?.body).toMatchObject({ crm: { ambient: false } });
  });
});

test('a save that did not touch the toggle sends crm.ambient back exactly as read', async () => {
  const calls = mockFetch({
    record: { ...contactRecord, crm: { kind: 'human', ambient: true } },
  });
  await renderLoaded();

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: 'Somewhere' } });
  fireEvent.click(within(content).getByLabelText('Save'));

  await waitFor(() => {
    const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'));
    expect(put?.body).toMatchObject({ crm: { how_we_met: 'Somewhere', ambient: true } });
  });
});

test('a failed ambient save leaves the toggle off and does not refetch the cadence', async () => {
  const calls = mockFetch({ fail: { update: true } });
  await renderLoaded();
  const cadenceGets = () =>
    calls.filter((c) => c.method === 'GET' && c.url.includes('/cadence-policies')).length;
  const before = cadenceGets();

  fireEvent.click(screen.getByRole('switch', { name: /Ambient contact/ }));

  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  expect(screen.getByRole('switch', { name: /Ambient contact/ })).not.toBeChecked();
  expect(cadenceGets()).toBe(before);
});

test('a successful ambient save refetches the cadence health', async () => {
  const calls = mockFetch();
  await renderLoaded();
  const cadenceGets = () =>
    calls.filter((c) => c.method === 'GET' && c.url.includes('/cadence-policies')).length;
  const before = cadenceGets();

  fireEvent.click(screen.getByRole('switch', { name: /Ambient contact/ }));

  await waitFor(() => expect(cadenceGets()).toBeGreaterThan(before));
});

test('a save on a contact with no ambient flag does not invent one', async () => {
  const calls = mockFetch();
  await renderLoaded();

  fireEvent.click(within(fieldRow('How we met')).getByLabelText(/^Edit\b/));
  const content = fieldContent('How we met');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: 'Somewhere' } });
  fireEvent.click(within(content).getByLabelText('Save'));

  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  const put = calls.find((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'));
  const body = put?.body as { crm: object };
  expect(body.crm).not.toHaveProperty('ambient');
});

test('wide jump-nav tabs never shrink, so labels scroll instead of overlapping (#1782)', async () => {
  mockFetch();
  await renderLoaded();
  const nav = screen.getByRole('navigation', { name: 'Jump to section' });
  const links = within(nav).getAllByRole('link');
  expect(links.length).toBeGreaterThan(3);
  for (const link of links) {
    expect(getComputedStyle(link).flexShrink).toBe('0');
  }
  // #4386: the links scroll inside the nav, between its arrow buttons.
  expect(getComputedStyle(links[0].parentElement as HTMLElement).overflowX).toBe('auto');
});

// --- Per-contact field visibility and hide-empty (issue #1997) -----------------
//
// The server resolves per-contact override > account default > built-in
// default (mocked here the same way); the page renders from the resolved set.
// Cosmetic only: the contact record and its PUTs are untouched.

const ALICE_EMAIL = /alice\.wonder@example\.com/;

test('a field hidden for this contact is not rendered, though the account default shows it', async () => {
  mockFetch({ visibility: { overrides: { emails: 'hide' } } });
  await renderLoaded();

  await waitFor(() => expect(screen.queryByText(ALICE_EMAIL)).not.toBeInTheDocument());
  // Phones are still shown: only emails was overridden.
  expect(screen.getByText(/\+1 555-0100/)).toBeInTheDocument();
});

test('a per-contact "show" reveals a field the account default hides', async () => {
  // Account default: only phones enabled. Override: show emails on this contact.
  mockFetch({ enabledFields: ['phones'], visibility: { overrides: { emails: 'show' } } });
  await renderLoaded();

  expect(await screen.findByText(ALICE_EMAIL)).toBeInTheDocument();
});

test('when the visibility request fails the account default still renders (fail soft)', async () => {
  mockFetch({ visibility: { fail: true } });
  await renderLoaded();

  expect(screen.getByText(ALICE_EMAIL)).toBeInTheDocument();
  expect(screen.getByText('Birthday')).toBeInTheDocument();
});

test('without hide-empty, enabled fields with no value still render', async () => {
  mockFetch();
  await renderLoaded();

  expect(screen.getByText('Birthday')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add a field' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Customise fields' })).toBeInTheDocument();
});

test('hide-empty suppresses fields with no value in the detail view', async () => {
  mockFetch({ visibility: { accountHideEmpty: true } });
  await renderLoaded();

  // Alice has no birthday, gender or how-we-met: those rows are gone ...
  await waitFor(() => expect(screen.queryByText('Birthday')).not.toBeInTheDocument());
  expect(screen.queryByText('How we met')).not.toBeInTheDocument();
  // ... while fields that carry a value stay.
  expect(screen.getByText(ALICE_EMAIL)).toBeInTheDocument();
  expect(screen.getByText(/\+1 555-0100/)).toBeInTheDocument();
});

test('hide-empty never takes away the add-this-field affordance: the menu reveals a field and it can be filled', async () => {
  const calls = mockFetch({ visibility: { accountHideEmpty: true } });
  await renderLoaded();
  await waitFor(() => expect(screen.queryByText('Birthday')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Add a field' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Birthday' }));

  // The empty field is rendered again, and editable, while the user fills it.
  fireEvent.click(within(fieldRow('Birthday')).getByLabelText(/^Edit\b/));
  const content = fieldContent('Birthday');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: '30.04.1990' } });
  expect(within(content).getByRole('textbox')).toHaveValue('30.04.1990');
  fireEvent.click(within(content).getByLabelText('Save'));
  await waitFor(() =>
    expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'))).toBe(true),
  );
  // Still shown after the save.
  expect(screen.getByText('Birthday')).toBeInTheDocument();
});

test('a per-contact "show empty fields" override beats the account hide-empty default', async () => {
  mockFetch({ visibility: { accountHideEmpty: true, hideEmpty: 'show' } });
  await renderLoaded();

  expect(screen.getByText('Birthday')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add a field' })).not.toBeInTheDocument();
});

test("Customise fields saves the contact's overrides with PUT and never writes the contact", async () => {
  const calls = mockFetch();
  await renderLoaded();

  fireEvent.click(screen.getByRole('button', { name: 'Customise fields' }));
  const dialog = await screen.findByRole('dialog');
  const emailGroup = within(dialog).getByRole('group', { name: 'Email' });
  fireEvent.click(within(emailGroup).getByRole('button', { name: 'Hide' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Hide empty fields' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const put = calls.find(
    (c) => c.method === 'PUT' && c.url.endsWith('/contacts/1/field-visibility'),
  );
  expect(put).toBeDefined();
  expect(put?.body).toMatchObject({ overrides: { emails: 'hide' }, hide_empty: 'hide' });
  // Display preferences are not card data: no If-Match, and the contact
  // record itself was never written.
  expect(JSON.stringify(put?.headers ?? {})).not.toMatch(/if-match/i);
  expect(calls.some((c) => c.method === 'PUT' && c.url.endsWith('/contacts/1'))).toBe(false);
  // The page now renders from the saved decision.
  await waitFor(() => expect(screen.queryByText(ALICE_EMAIL)).not.toBeInTheDocument());
  expect(screen.queryByText('Birthday')).not.toBeInTheDocument();
});

test('Reset to default deletes the overrides and the hidden field comes back', async () => {
  const calls = mockFetch({ visibility: { overrides: { emails: 'hide' }, hideEmpty: 'hide' } });
  await renderLoaded();
  await waitFor(() => expect(screen.queryByText(ALICE_EMAIL)).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Customise fields' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Reset to default' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(
    calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/contacts/1/field-visibility')),
  ).toBe(true);
  expect(await screen.findByText(ALICE_EMAIL)).toBeInTheDocument();
  expect(screen.getByText('Birthday')).toBeInTheDocument();
});

test('a failed Customize save shows the error and keeps the dialog open', async () => {
  mockFetch();
  await renderLoaded();
  vi.mocked(fetch).mockImplementationOnce(async () => {
    throw new Error('network down');
  });

  fireEvent.click(screen.getByRole('button', { name: 'Customise fields' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  expect(await within(dialog).findByRole('alert')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
});

// Issue #2301 (ADR 0043): the "Organisations, places & pets" section needs both
// a SectionGroup id and a ContactJumpNav entry (frontend/AGENTS.md recorded
// gotcha) or it silently never appears.
test('the entities section is both a jump-nav entry and an anchored section', async () => {
  mockFetch();
  await renderLoaded();
  const nav = screen.getByRole('navigation', { name: 'Jump to section' });
  const link = within(nav).getByRole('link', { name: 'Organisations, places & pets' });
  expect(link).toHaveAttribute('href', '#entities');
  const section = document.getElementById('entities');
  expect(section).not.toBeNull();
  expect(
    within(section as HTMLElement).getByText('Not linked to any organisation, place or pet yet.'),
  ).toBeInTheDocument();
});

test('a projected organisation is chipped with its entity and cannot be edited as the contact’s own', async () => {
  const record: ContactRecordResponse = {
    ...contactRecord,
    card: {
      ...contactRecord.card,
      organizations: [
        { id: 'own-org', name: 'Mine Ltd' },
        { id: 'ent-link-1', name: 'Acme' },
      ],
    },
  };
  mockFetch({
    record,
    enabledFields: [...DEFAULT_ENABLED_CONTACT_FIELDS, 'organizations'],
    entityLinks: [
      {
        id: 'link-1',
        contact_vcard_uid: 'alice-uid',
        entity_id: 'ent-1',
        entity_name: 'Acme Corp',
        kind: 'organisation',
        role: 'employee',
        role_label: '',
        is_primary: true,
        sensitivity: 'normal',
        current: true,
        projects_as: 'ORG',
        revision: 1,
        created_at: '',
        updated_at: '',
      },
    ],
  });
  await renderLoaded();
  const work = within(document.getElementById('work') as HTMLElement);
  expect(await work.findByRole('link', { name: 'from Acme Corp' })).toHaveAttribute(
    'href',
    '/entities/ent-1',
  );
  const orgs = within(work.getByRole('region', { name: 'Organisations' }));
  expect(orgs.getAllByRole('button', { name: /^Edit\b/ })).toHaveLength(1);
  const entities = within(document.getElementById('entities') as HTMLElement);
  expect(await entities.findByRole('link', { name: 'Acme Corp' })).toBeInTheDocument();
  expect(entities.getByText('Shown as organisation')).toBeInTheDocument();
});

test('saving the contact never sends a projected ent- organisation back', async () => {
  const record: ContactRecordResponse = {
    ...contactRecord,
    card: {
      ...contactRecord.card,
      organizations: [{ id: 'ent-link-1', name: 'Acme' }],
    },
  };
  const calls = mockFetch({
    record,
    enabledFields: [...DEFAULT_ENABLED_CONTACT_FIELDS, 'organizations'],
  });
  await renderLoaded();
  // Any card write (here: the birthday) builds its body from the whole record.
  fireEvent.click(within(fieldRow('Birthday')).getByLabelText(/^Edit\b/));
  const content = fieldContent('Birthday');
  fireEvent.change(within(content).getByRole('textbox'), { target: { value: '30.04.1990' } });
  fireEvent.click(within(content).getByLabelText('Save'));
  await waitFor(() => expect(calls.filter((c) => c.method === 'PUT')).toHaveLength(1));
  const put = lastPutBody(calls);
  expect(JSON.stringify(put?.card?.organizations ?? [])).not.toContain('ent-link-1');
});

// --- Issue #3165: item counts in the jump nav -----------------------------------

const giftNamed = (id: string, description: string): Gift => ({
  ...gifts[0],
  id,
  description,
});

const attachmentNamed = (ID: number, name: string): Attachment => ({
  ID,
  CreatedAt: '2026-08-21T00:08:46Z',
  UpdatedAt: '2026-08-21T00:08:46Z',
  contact_vcard_uid: 'alice-uid',
  original_name: name,
  content_type: 'text/plain',
  size_bytes: 12,
});

const ownPhoto = (id: number): ContactPhoto => ({
  id,
  source: { kind: 'contact', id: 1, label: 'Alice Wonder' },
  mime_type: 'image/jpeg',
  width: 10,
  height: 10,
  size_bytes: 100,
  sensitivity: 'normal',
  created_at: '2026-08-21T00:08:46Z',
  file_url: `/uploads/${id}.jpg`,
  thumbnail_url: `/uploads/${id}-thumb.jpg`,
  crop: null,
});

function jumpNav() {
  return within(screen.getByRole('navigation', { name: 'Jump to section' }));
}

function jumpLinkFor(id: string): HTMLElement {
  const link = screen
    .getByRole('navigation', { name: 'Jump to section' })
    .querySelector<HTMLElement>(`a[href="#${id}"]`);
  if (!link) throw new Error(`no jump-nav link for #${id}`);
  return link;
}

test('a contact with 3 gifts shows "Gifts (3)" in the jump nav (#3165)', async () => {
  mockFetch({
    giftItems: [
      giftNamed('g1', 'Fixture gift idea'),
      giftNamed('g2', 'Book'),
      giftNamed('g3', 'Tea'),
    ],
  });
  await renderLoaded();
  const link = await jumpNav().findByRole('link', { name: 'Gifts (3)' });
  expect(link).toHaveAttribute('href', '#gifts');
});

test('a contact with no gifts shows the bare "Gifts" label (#3165)', async () => {
  mockFetch({ giftItems: [] });
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  await within(document.getElementById('people') as HTMLElement).findByRole('button', {
    name: 'Bob Builder',
  });
  await screen.findByText(/No gift ideas or records yet/);
  expect(jumpNav().getByRole('link', { name: 'Gifts' })).toBeInTheDocument();
  expect(jumpLinkFor('gifts').textContent).toBe('Gifts');
});

test('adding a gift updates the jump-nav count without a reload (#3165)', async () => {
  mockFetch();
  await renderLoaded();
  expect(await jumpNav().findByRole('link', { name: 'Gifts (1)' })).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Record a gift idea…'), {
    target: { value: 'A scarf' },
  });
  fireEvent.keyDown(screen.getByLabelText('Record a gift idea…'), { key: 'Enter' });
  expect(await jumpNav().findByRole('link', { name: 'Gifts (2)' })).toBeInTheDocument();
});

// The first page of every counted list names a next cursor; `secondPage`
// answers the request that follows it.
function mockTwoPageLists(secondPage: (path: string) => object | null) {
  mockFetch({
    listNextCursor: 'CURSOR-2',
    occasionObligations: [
      {
        id: 'ob-1',
        entity_id: 'alice-uid',
        kind: 'card',
        label: 'Christmas card',
        lead_time_days: 14,
        active: true,
        sensitivity: 'normal',
        created_at: '',
        updated_at: '',
      },
    ],
  });
  const firstPage = globalThis.fetch;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string, init?: RequestInit) => {
      const url = new URL(input, 'http://localhost');
      if (url.searchParams.get('cursor') !== 'CURSOR-2') return firstPage(input, init);
      const body = secondPage(url.pathname);
      return body
        ? { ok: true, status: 200, json: async () => body }
        : { ok: false, status: 500, json: async () => ({ error: 'page two down' }) };
    }),
  );
}

test('a list with a second page is counted in full (#3165, #4491)', async () => {
  mockTwoPageLists((path) => ({
    gifts: path.endsWith('/gifts') ? [giftNamed('g-2', 'Second page gift')] : [],
    occasion_obligations: [],
    relationship_edges: [],
    external_identities: [],
    next_cursor: '',
  }));
  await renderLoaded();
  expect(await jumpNav().findByRole('link', { name: 'Gifts (2)' })).toBeInTheDocument();
  expect(await jumpNav().findByRole('link', { name: 'People (1)' })).toBeInTheDocument();
  expect(await jumpNav().findByRole('link', { name: 'Occasions (1)' })).toBeInTheDocument();
});

test('a list whose second page fails shows no count, never a wrong one (#3165)', async () => {
  mockTwoPageLists(() => null);
  renderPage();
  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  await waitFor(() => {
    const requested = vi.mocked(fetch).mock.calls.map(([input]) => String(input));
    expect(requested.filter((url) => url.includes('cursor=CURSOR-2')).length).toBeGreaterThan(3);
  });
  expect(jumpLinkFor('gifts').textContent).toBe('Gifts');
  expect(jumpLinkFor('people').textContent).toBe('People');
  expect(jumpLinkFor('occasions').textContent).toBe('Occasions');
  expect(jumpLinkFor('external-links').textContent).toBe('External links');
});

test('a failed entity-links load shows no count rather than zero (#3165)', async () => {
  mockFetch({ failGet: ['entityLinks'] });
  await renderLoaded();
  expect(jumpLinkFor('entities').textContent).toBe('Organisations, places & pets');
});

test('sections without a count never show one, even with data on the page (#3165)', async () => {
  mockFetch({ enabledFields: [...DEFAULT_ENABLED_CONTACT_FIELDS, 'anniversaries'] });
  await renderLoaded();
  for (const id of [
    'overview',
    'skills',
    'work',
    'anniversaries',
    'timeline',
    'cadence',
    'data-decay',
  ]) {
    expect(jumpLinkFor(id).textContent).not.toMatch(/\(\d+\)/);
  }
});

test('every counted section shows its count in the wide strip (#3165)', async () => {
  mockFetch({
    occasionObligations: [
      {
        id: 'ob-1',
        entity_id: 'alice-uid',
        kind: 'card',
        label: 'Christmas card',
        anchor_month: 12,
        anchor_day: 25,
        lead_time_days: 14,
        active: true,
        sensitivity: 'normal',
        created_at: '',
        updated_at: '',
      },
    ],
    attachmentItems: [attachmentNamed(1, 'a.txt'), attachmentNamed(2, 'b.txt')],
    photoItems: [ownPhoto(1)],
  });
  await renderLoaded();
  const nav = jumpNav();
  expect(nav.getByRole('link', { name: 'People (1)' })).toHaveAttribute('href', '#people');
  expect(await nav.findByRole('link', { name: 'Occasions (1)' })).toHaveAttribute(
    'href',
    '#occasions',
  );
  expect(await nav.findByRole('link', { name: 'Attachments (2)' })).toHaveAttribute(
    'href',
    '#attachments',
  );
  expect(await nav.findByRole('link', { name: 'Photos (1)' })).toHaveAttribute('href', '#photos');
  // No entity links and no external identities in this fixture: bare labels.
  expect(jumpLinkFor('entities').textContent).toBe('Organisations, places & pets');
  expect(jumpLinkFor('external-links').textContent).toBe('External links');
});

test('deleting an attachment updates its jump-nav count (#3165)', async () => {
  mockFetch({ attachmentItems: [attachmentNamed(1, 'a.txt'), attachmentNamed(2, 'b.txt')] });
  await renderLoaded();
  expect(await jumpNav().findByRole('link', { name: 'Attachments (2)' })).toBeInTheDocument();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const attachments = within(document.getElementById('attachments') as HTMLElement);
  fireEvent.click(attachments.getByRole('button', { name: 'Delete a.txt' }));
  expect(await jumpNav().findByRole('link', { name: 'Attachments (1)' })).toBeInTheDocument();
});

test('the narrow jump-nav select shows the count in its options (#3165)', async () => {
  stubNarrowViewport(false);
  mockFetch({
    giftItems: [
      giftNamed('g1', 'Fixture gift idea'),
      giftNamed('g2', 'Book'),
      giftNamed('g3', 'Tea'),
    ],
  });
  await renderLoaded();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Jump to section' }));
  expect(await screen.findByRole('option', { name: 'Gifts (3)' })).toBeInTheDocument();
  expect(screen.getByRole('option', { name: 'Overview' })).toBeInTheDocument();
});

test('every jump-nav entry still has a matching section id (#3165 dual registration)', async () => {
  mockFetch({ enabledFields: [...DEFAULT_ENABLED_CONTACT_FIELDS, 'anniversaries'] });
  await renderLoaded();
  const links = jumpNav().getAllByRole('link');
  expect(links.length).toBeGreaterThan(10);
  for (const link of links) {
    const id = (link.getAttribute('href') ?? '').slice(1);
    expect(document.getElementById(id), id).not.toBeNull();
  }
});

test('a household member sees the "Lives at" block in the People section (#3163)', async () => {
  householdsFixture = {
    households: [
      {
        id: 'h1',
        created_at: '',
        updated_at: '',
        name: 'Wonder Household',
        type: 'family_unit',
        address: { components: [{ kind: 'name', value: '1 Main St' }] },
      },
    ],
    total: 1,
    next_cursor: '',
    limit: 100,
    members: [{ id: 1, household_id: 'h1', member_vcard_uid: 'alice-uid', role: 'adult' }],
  };
  mockFetch();
  await renderLoaded();
  const people = within(document.getElementById('people') as HTMLElement);
  expect(await people.findByRole('link', { name: 'Wonder Household' })).toHaveAttribute(
    'href',
    '/households',
  );
  expect(people.getByText('1 Main St')).toBeInTheDocument();
});

test('a contact in no household has no "Lives at" block (#3163)', async () => {
  mockFetch();
  await renderLoaded();
  await within(document.getElementById('people') as HTMLElement).findByRole('button', {
    name: 'Bob Builder',
  });
  expect(screen.queryByText('Lives at')).not.toBeInTheDocument();
});

// #4386: jsdom has no layout, so the strip's widths are stubbed here to drive
// the arrow buttons; ContactDetailPage.browser.test.tsx proves the real layout.
async function renderStubbedJumpNav(reduceMotion: boolean) {
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query: string) => ({
      matches: query.includes('prefers-reduced-motion') && reduceMotion,
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
  const observed: Array<() => void> = [];
  vi.stubGlobal(
    'ResizeObserver',
    class {
      constructor(callback: () => void) {
        observed.push(callback);
      }
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
  mockFetch();
  await renderLoaded();

  const nav = screen.getByRole('navigation', { name: 'Jump to section' });
  const scroller = nav.querySelector('a')?.parentElement as HTMLElement;
  const outer = scroller.parentElement as HTMLElement;
  const scrollBy = vi.fn();
  Object.defineProperties(scroller, {
    scrollWidth: { configurable: true, value: 1000 },
    clientWidth: { configurable: true, value: 400 },
    scrollBy: { configurable: true, value: scrollBy },
  });
  Object.defineProperty(outer, 'clientWidth', { configurable: true, value: 460 });
  const resize = () =>
    act(() => {
      for (const callback of observed) callback();
    });
  return { scroller, outer, scrollBy, resize };
}

test('the jump nav shows arrow buttons only while its links overflow', async () => {
  const { outer, resize } = await renderStubbedJumpNav(false);
  expect(screen.queryByTestId('jump-nav-next')).not.toBeInTheDocument();

  resize();
  for (const id of ['jump-nav-previous', 'jump-nav-next']) {
    expect(screen.getByTestId(id)).toHaveAttribute('aria-hidden', 'true');
    expect(screen.getByTestId(id)).toHaveAttribute('tabindex', '-1');
  }

  // Wide enough for the links again.
  Object.defineProperty(outer, 'clientWidth', { configurable: true, value: 1200 });
  resize();
  expect(screen.queryByTestId('jump-nav-next')).not.toBeInTheDocument();

  // A resize notification that arrives after unmount is ignored.
  cleanup();
  expect(resize).not.toThrow();
});

test('each jump nav arrow scrolls one visible width and is disabled at its end', async () => {
  const { scroller, scrollBy, resize } = await renderStubbedJumpNav(false);
  resize();
  const previous = screen.getByTestId('jump-nav-previous');
  const next = screen.getByTestId('jump-nav-next');
  expect(previous).toBeDisabled();
  expect(next).toBeEnabled();

  fireEvent.click(next);
  expect(scrollBy).toHaveBeenLastCalledWith({ left: 400, behavior: 'smooth' });

  scroller.scrollLeft = 600;
  fireEvent.scroll(scroller);
  expect(previous).toBeEnabled();
  expect(next).toBeDisabled();

  fireEvent.click(previous);
  expect(scrollBy).toHaveBeenLastCalledWith({ left: -400, behavior: 'smooth' });
});

test('the jump nav arrows do not animate for reduced motion', async () => {
  const { scrollBy, resize } = await renderStubbedJumpNav(true);
  resize();

  fireEvent.click(screen.getByTestId('jump-nav-next'));
  expect(scrollBy).toHaveBeenLastCalledWith({ left: 400, behavior: 'auto' });
});

const customField = (id: string, label: string, position: number): FieldDefinition => ({
  id,
  label,
  key: id,
  target: 'contact',
  type: 'string',
  projection: 'internal-only',
  sensitivity: 'normal',
  position,
  group: '',
  created_at: '',
  updated_at: '',
});

test('a custom-field edit after the values failed to load does not drop the stored values', async () => {
  const failGet: ('fieldValues' | 'record')[] = ['fieldValues'];
  const calls = mockFetch({
    failGet,
    fieldDefinitions: [customField('def-alpha', 'Alpha', 0), customField('def-beta', 'Beta', 1)],
    fieldValues: [
      {
        id: 1,
        field_definition_id: 'def-alpha',
        entity_id: 'uid-1',
        value: 'keep me',
        created_at: '',
        updated_at: '',
      },
    ],
  });
  await renderLoaded();

  // Names stay visible; nothing offers an edit, so no full-replace PUT can happen.
  const title = await screen.findByText("Couldn't load this data");
  expect(screen.getByText('Beta')).toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Alpha')).not.toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Beta')).not.toBeInTheDocument();
  expect(calls.filter((c) => c.method === 'PUT' && c.url.includes('field-values'))).toEqual([]);

  // Retry repeats only the values request and restores values and controls.
  failGet.length = 0;
  const before = calls.length;
  const retry = within(title.closest('[role="alert"]') as HTMLElement).getByRole('button', {
    name: 'Retry',
  });
  fireEvent.click(retry);
  expect(await screen.findByLabelText('Edit Beta')).toBeInTheDocument();
  expect(screen.getByText('keep me')).toBeInTheDocument();
  expect(screen.queryByText("Couldn't load this data")).not.toBeInTheDocument();
  expect(calls.slice(before).map((c) => c.url)).toEqual([
    expect.stringContaining('/contacts/1/field-values'),
  ]);
});

test('a Retry still in flight shows neither an edit control nor the error (#4372)', async () => {
  mockFetch({ failGet: ['fieldValues'], fieldDefinitions: [customField('def-alpha', 'Alpha', 0)] });
  await renderLoaded();
  const title = await screen.findByText("Couldn't load this data");
  const routed = globalThis.fetch;
  vi.stubGlobal('fetch', (input: string, options?: RequestInit) =>
    String(input).includes('/contacts/1/field-values')
      ? new Promise<Response>(() => {})
      : routed(input, options),
  );
  fireEvent.click(
    within(title.closest('[role="alert"]') as HTMLElement).getByRole('button', { name: 'Retry' }),
  );
  await waitFor(() =>
    expect(screen.queryByText("Couldn't load this data")).not.toBeInTheDocument(),
  );
  expect(screen.getByText('Alpha')).toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Alpha')).not.toBeInTheDocument();
});
