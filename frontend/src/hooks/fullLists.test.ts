// Issues #4491 and #4531: the server caps every list page at 100, whatever `limit` asks
// for, so a hook that needs the whole list must follow `next_cursor`. These
// tests stub `fetch`, not the API modules, so they hold for any split between
// the hooks and src/api.
import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { useEffect } from 'react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { useCircles } from './useCircles';
import { useConversationAgenda } from './useConversationAgenda';
import { useExternalLinks } from './useExternalLinks';
import { useGifts } from './useGifts';
import { useHouseholds } from './useHouseholds';
import { useLifeEvents } from './useLifeEvents';
import { useOccasionEvents } from './useOccasionEvents';
import { useOccasionObligations } from './useOccasionObligations';
import { usePreferences } from './usePreferences';
import { useRelationshipEdges } from './useRelationshipEdges';
import { useTags } from './useTags';

const SERVER_MAX_LIMIT = 100;

interface Row {
  id: string;
}

type Reply = { ok: boolean; status: number; json: () => Promise<unknown> };

interface ListView {
  items: Row[];
  // One entry per container, or null for a list without memberships.
  memberships: { containerId: string; uid: string }[] | null;
  loading: boolean;
  error: string | null;
  refresh: () => Promise<void>;
}

interface ListCase {
  name: string;
  path: string;
  itemsKey: string;
  // The response key and foreign key of the membership rows, if any.
  membership?: { key: string; idField: string; uidField: string };
  query: Record<string, string>;
  // Fields a row needs besides id and name.
  row?: (id: string) => object;
  // Another endpoint the hook calls on each refresh. It answers with
  // `companionBody` and stays out of `requests`.
  companion?: string;
  companionBody?: object;
  // The hook under test; `uid` is the contact, for a list kept per contact.
  useList: (uid: string) => ListView;
}

// Some hooks leave the first load to their page; this does what the page does.
function useLoadOnMount(refresh: () => Promise<void>) {
  useEffect(() => {
    void refresh();
  }, [refresh]);
}

const cases: ListCase[] = [
  {
    name: 'useCircles',
    path: '/circles',
    itemsKey: 'circles',
    membership: { key: 'members', idField: 'circle_id', uidField: 'member_vcard_uid' },
    query: { include_members: 'true' },
    useList: () => {
      const { circles, members, loading, error, refresh } = useCircles();
      return {
        items: circles,
        memberships: members.map((m) => ({ containerId: m.circle_id, uid: m.member_vcard_uid })),
        loading,
        error,
        refresh,
      };
    },
  },
  {
    name: 'useTags',
    path: '/tags',
    itemsKey: 'tags',
    membership: { key: 'contacts', idField: 'tag_id', uidField: 'contact_vcard_uid' },
    query: { include_contacts: 'true' },
    useList: () => {
      const { tags, contacts, loading, error, refresh } = useTags();
      return {
        items: tags,
        memberships: contacts.map((c) => ({ containerId: c.tag_id, uid: c.contact_vcard_uid })),
        loading,
        error,
        refresh,
      };
    },
  },
  {
    name: 'useHouseholds',
    path: '/households',
    itemsKey: 'households',
    membership: { key: 'members', idField: 'household_id', uidField: 'member_vcard_uid' },
    query: { include_members: 'true' },
    useList: () => {
      const { households, members, loading, error, refresh } = useHouseholds();
      return {
        items: households,
        memberships: members.map((m) => ({ containerId: m.household_id, uid: m.member_vcard_uid })),
        loading,
        error,
        refresh,
      };
    },
  },
  {
    name: 'usePreferences',
    path: '/preferences',
    itemsKey: 'preferences',
    query: { entity_id: 'uid-1' },
    useList: (uid) => {
      const { preferences, loading, error, refresh } = usePreferences(uid);
      return { items: preferences, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useOccasionEvents',
    path: '/occasion-events',
    itemsKey: 'occasion_events',
    query: {},
    useList: () => {
      const { events, loading, error, refresh } = useOccasionEvents();
      return { items: events, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useOccasionObligations',
    path: '/occasion-obligations',
    itemsKey: 'occasion_obligations',
    query: { entity_id: 'uid-1' },
    useList: (uid) => {
      const { obligations, loading, error, refresh } = useOccasionObligations(uid);
      return { items: obligations, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useRelationshipEdges',
    path: '/relationship-edges',
    itemsKey: 'relationship_edges',
    query: { contact_id: 'uid-1' },
    row: (id) => ({ source_id: 'uid-1', target_id: `uid-of-${id}`, status: 'confirmed' }),
    // The names of the other parties.
    companion: '/contacts',
    companionBody: { contacts: [] },
    useList: (uid) => {
      const { edges, loading, error, refreshRelationshipEdges } = useRelationshipEdges(uid);
      useLoadOnMount(refreshRelationshipEdges);
      return { items: edges, memberships: null, loading, error, refresh: refreshRelationshipEdges };
    },
  },
  {
    name: 'useExternalLinks identities',
    path: '/external-identities',
    itemsKey: 'external_identities',
    query: { contact_id: 'uid-1' },
    companion: '/external-activities',
    companionBody: { external_activities: [], next_cursor: '' },
    useList: (uid) => {
      const { identities, loading, error, refresh } = useExternalLinks(uid);
      useLoadOnMount(refresh);
      return { items: identities, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useExternalLinks activities',
    path: '/external-activities',
    itemsKey: 'external_activities',
    query: { contact_id: 'uid-1' },
    companion: '/external-identities',
    companionBody: { external_identities: [], next_cursor: '' },
    useList: (uid) => {
      const { activities, loading, error, refresh } = useExternalLinks(uid);
      useLoadOnMount(refresh);
      return { items: activities, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useGifts',
    path: '/gifts',
    itemsKey: 'gifts',
    query: { entity_id: 'uid-1' },
    useList: (uid) => {
      const { items, loading, error, refresh } = useGifts(uid);
      useLoadOnMount(refresh);
      return { items, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useConversationAgenda',
    path: '/conversation-agenda',
    itemsKey: 'conversation_agenda',
    query: { entity_id: 'uid-1' },
    useList: (uid) => {
      const { items, loading, error, refresh } = useConversationAgenda(uid);
      useLoadOnMount(refresh);
      return { items, memberships: null, loading, error, refresh };
    },
  },
  {
    name: 'useLifeEvents',
    path: '/life-events',
    itemsKey: 'life_events',
    query: { entity_id: 'uid-1' },
    row: () => ({ entity_id: 'uid-1', type: 'moved' }),
    useList: (uid) => {
      const { events, loading, error, refresh } = useLifeEvents(uid);
      return { items: events, memberships: null, loading, error, refresh };
    },
  },
];

// Zero-padded so that name order, which useCircles sorts by, is index order.
function ids(prefix: string, count: number): string[] {
  return Array.from({ length: count }, (_, i) => `${prefix}-${String(i + 1).padStart(3, '0')}`);
}

function ok(body: unknown): Reply {
  return { ok: true, status: 200, json: async () => body };
}

function failure(message: string): Reply {
  return { ok: false, status: 500, json: async () => ({ error: message }) };
}

// The server's reply for one page of `all`: capped at 100 rows, with the
// memberships of the rows on that page only.
function pageReply(c: ListCase, all: string[], url: URL): Reply {
  const limit = Math.min(Number(url.searchParams.get('limit')), SERVER_MAX_LIMIT);
  const start = Number((url.searchParams.get('cursor') ?? 'after-0').replace('after-', ''));
  const page = all.slice(start, start + limit);
  const end = start + page.length;
  const membership = c.membership;
  return ok({
    [c.itemsKey]: page.map((id) => ({ id, name: id, ...c.row?.(id) })),
    ...(membership && {
      [membership.key]: page.map((id, i) => ({
        id: start + i + 1,
        [membership.idField]: id,
        [membership.uidField]: `uid-of-${id}`,
      })),
    }),
    total: all.length,
    next_cursor: end < all.length ? `after-${end}` : '',
    limit,
  });
}

function membershipsOf(c: ListCase, all: string[]) {
  return c.membership ? all.map((id) => ({ containerId: id, uid: `uid-of-${id}` })) : null;
}

let requests: URL[];

function serve(respond: (url: URL) => Reply | Promise<Reply>, c?: ListCase) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
      if (c?.companion && url.pathname.endsWith(c.companion)) return ok(c.companionBody);
      requests.push(url);
      return respond(url);
    }),
  );
}

beforeEach(() => {
  silenceAppConsoleErrors();
  requests = [];
});

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe.each(cases)('$name loads the whole list (#4491)', (c) => {
  test('collects every item and membership past the first page, in one update', async () => {
    const all = ids('item', 101);
    serve((url) => pageReply(c, all, url), c);

    const renderedCounts = new Set<number>();
    const { result } = renderHook(() => {
      const view = c.useList('uid-1');
      renderedCounts.add(view.items.length);
      return view;
    });
    await waitFor(() => expect(result.current.loading).toBe(false));

    expect(result.current.items.map((item) => item.id)).toEqual(all);
    expect(result.current.memberships).toEqual(membershipsOf(c, all));
    expect(result.current.error).toBeNull();
    // A partial list is never shown.
    expect([...renderedCounts]).toEqual([0, 101]);

    expect(requests.map((url) => url.searchParams.get('cursor'))).toEqual([null, 'after-100']);
    for (const url of requests) {
      expect(url.pathname.endsWith(c.path)).toBe(true);
      expect(Object.fromEntries(url.searchParams)).toMatchObject({ limit: '100', ...c.query });
    }
  });

  test('a failing second page sets the error and keeps the previous list', async () => {
    const before = ids('old', 2);
    serve((url) => pageReply(c, before, url), c);
    const { result } = renderHook(() => c.useList('uid-1'));
    await waitFor(() => expect(result.current.items).toHaveLength(2));

    const after = ids('new', 101);
    serve(
      (url) =>
        url.searchParams.has('cursor') ? failure('page two down') : pageReply(c, after, url),
      c,
    );
    await act(async () => {
      await result.current.refresh();
    });

    expect(result.current.error).toBe('page two down');
    expect(result.current.loading).toBe(false);
    expect(result.current.items.map((item) => item.id)).toEqual(before);
    expect(result.current.memberships).toEqual(membershipsOf(c, before));
  });

  test('makes exactly one request for 100 items', async () => {
    const all = ids('item', 100);
    serve((url) => pageReply(c, all, url), c);

    const { result } = renderHook(() => c.useList('uid-1'));
    await waitFor(() => expect(result.current.loading).toBe(false));

    expect(result.current.items).toHaveLength(100);
    expect(requests).toHaveLength(1);
  });

  // The first refresh is held open until the second has finished.
  async function overtakenRefresh(lateReply: (url: URL) => Reply) {
    const newest = ids('newest', 2);
    serve((url) => pageReply(c, [], url), c);
    const { result } = renderHook(() => c.useList('uid-1'));
    await waitFor(() => expect(result.current.loading).toBe(false));

    let release!: () => void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    serve(async (url) => {
      await held;
      return lateReply(url);
    }, c);
    let older!: Promise<void>;
    act(() => {
      older = result.current.refresh();
    });
    serve((url) => pageReply(c, newest, url), c);
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.items.map((item) => item.id)).toEqual(newest);

    await act(async () => {
      release();
      await older;
    });
    return { view: result.current, newest };
  }

  test('ignores an older refresh that finishes last', async () => {
    const { view, newest } = await overtakenRefresh((url) => pageReply(c, ids('stale', 3), url));

    expect(view.items.map((item) => item.id)).toEqual(newest);
    expect(view.memberships).toEqual(membershipsOf(c, newest));
    expect(view.loading).toBe(false);
  });

  test('ignores the error of an older refresh that fails last', async () => {
    const { view, newest } = await overtakenRefresh(() => failure('stale failure'));

    expect(view.error).toBeNull();
    expect(view.items.map((item) => item.id)).toEqual(newest);
  });
});

test('useCircles and useTags name the circles and tags of a contact from page two (#4491)', async () => {
  const all = ids('item', 101);
  serve((url) => pageReply(cases[url.pathname.endsWith('/tags') ? 1 : 0], all, url));

  const { result } = renderHook(() => ({ circles: useCircles(), tags: useTags() }));
  await waitFor(() => {
    expect(result.current.circles.loading).toBe(false);
    expect(result.current.tags.loading).toBe(false);
  });

  expect(result.current.circles.circleNamesByUid.get('uid-of-item-101')).toEqual(['item-101']);
  expect(result.current.tags.tagNamesByUid.get('uid-of-item-101')).toEqual(['item-101']);
});

describe.each(cases.filter((c) => c.query.entity_id || c.query.contact_id))(
  '$name for another contact (#4491)',
  (c) => {
    test('ignores a late answer for the contact shown before', async () => {
      let release!: () => void;
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      serve(async (url) => {
        const uid = url.searchParams.get('entity_id') ?? url.searchParams.get('contact_id');
        if (uid === 'uid-a') await held;
        return pageReply(c, [`row-of-${uid}`], url);
      }, c);

      const { result, rerender } = renderHook(({ uid }) => c.useList(uid), {
        initialProps: { uid: 'uid-a' },
      });
      rerender({ uid: 'uid-b' });
      await waitFor(() =>
        expect(result.current.items.map((item) => item.id)).toEqual(['row-of-uid-b']),
      );

      await act(async () => {
        release();
        await held;
        // Let the late answer run through the hook.
        await new Promise((resolve) => setTimeout(resolve, 0));
      });

      expect(result.current.items.map((item) => item.id)).toEqual(['row-of-uid-b']);
      expect(result.current.loading).toBe(false);
    });
  },
);

function caseNamed(name: string): ListCase {
  const found = cases.find((c) => c.name === name);
  if (!found) throw new Error(`no case ${name}`);
  return found;
}

test('useExternalLinks keeps both lists when a second page of one fails (#4491)', async () => {
  const identities = caseNamed('useExternalLinks identities');
  const activities = caseNamed('useExternalLinks activities');
  const caseFor = (url: URL) => (url.pathname.endsWith(identities.path) ? identities : activities);
  serve((url) => pageReply(caseFor(url), ids('old', 1), url));
  const { result } = renderHook(() => useExternalLinks('uid-1'));
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.identities).toHaveLength(1);
  expect(result.current.activities).toHaveLength(1);

  serve((url) =>
    url.searchParams.has('cursor')
      ? failure('page two down')
      : pageReply(caseFor(url), ids('new', caseFor(url) === activities ? 101 : 2), url),
  );
  await act(async () => {
    await result.current.refresh();
  });

  expect(result.current.error).toBe('page two down');
  expect(result.current.identities.map((i) => i.id)).toEqual(['old-001']);
  expect(result.current.activities.map((a) => a.id)).toEqual(['old-001']);
});

// Answers a lookup by vcard_uid with one contact per uid.
function contactsReply(url: URL): Reply {
  const uids = url.searchParams.getAll('vcard_uid');
  return ok({ contacts: uids.map((uid, i) => ({ id: i + 1, uid, display_name: uid })) });
}

describe('useRelationshipEdges names the other parties (#4491)', () => {
  const edgesCase = caseNamed('useRelationshipEdges');
  // docker/nginx.conf's large_client_header_buffers: a longer request line is
  // refused with 414.
  const PROXY_MAX_REQUEST_LINE = 8 * 1024;

  test('for every edge of every page, within the proxy URL limit', async () => {
    // UUIDs, as real contacts have: 250 of them do not fit one URL.
    const all = ids('00000000-0000-4000-8000-000000000', 250).map((id) =>
      id.replace(/-(\d+)$/, '$1'),
    );
    serve((url) => {
      if (!url.pathname.endsWith('/contacts')) return pageReply(edgesCase, all, url);
      const requestLine = `GET ${url.pathname}${url.search} HTTP/1.1`;
      return requestLine.length > PROXY_MAX_REQUEST_LINE
        ? failure('414 Request-URI Too Large')
        : contactsReply(url);
    });
    const { result } = renderHook(() => useRelationshipEdges('uid-1'));
    await act(async () => {
      await result.current.refreshRelationshipEdges();
    });

    expect(result.current.error).toBeNull();
    expect(result.current.edges).toHaveLength(250);
    expect([...result.current.contactsByUid.keys()].sort()).toEqual(
      all.map((id) => `uid-of-${id}`),
    );
  });

  test('and ignores the names of an older refresh that arrive last', async () => {
    let release!: () => void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    let namesRequested = false;
    serve(async (url) => {
      if (!url.pathname.endsWith('/contacts')) return pageReply(edgesCase, ['stale'], url);
      namesRequested = true;
      await held;
      return contactsReply(url);
    });
    const { result } = renderHook(() => useRelationshipEdges('uid-1'));
    let older!: Promise<void>;
    act(() => {
      older = result.current.refreshRelationshipEdges();
    });
    await waitFor(() => expect(namesRequested).toBe(true));

    serve((url) =>
      url.pathname.endsWith('/contacts') ? contactsReply(url) : pageReply(edgesCase, ['new'], url),
    );
    await act(async () => {
      await result.current.refreshRelationshipEdges();
    });
    await act(async () => {
      release();
      await older;
    });

    expect(result.current.edges.map((e) => e.id)).toEqual(['new']);
    expect([...result.current.contactsByUid.keys()]).toEqual(['uid-of-new']);
  });
});

describe('useLifeEvents total and related contacts (#4531)', () => {
  // Each event is related to one other contact, `uid-of-<event id>`.
  const eventsCase: ListCase = {
    ...caseNamed('useLifeEvents'),
    row: (id) => ({ entity_id: 'uid-1', type: 'moved', related_entity_ids: [`uid-of-${id}`] }),
  };
  const isLookup = (url: URL) => url.pathname.endsWith('/contacts');

  test('come from every page, looked up once', async () => {
    const all = ids('item', 101);
    serve((url) => (isLookup(url) ? contactsReply(url) : pageReply(eventsCase, all, url)));

    const renderedTotals = new Set<number>();
    const { result } = renderHook(() => {
      const view = useLifeEvents('uid-1');
      renderedTotals.add(view.total);
      return view;
    });
    await waitFor(() => expect(result.current.loading).toBe(false));

    const relatedUids = all.map((id) => `uid-of-${id}`);
    expect(result.current.error).toBeNull();
    expect(result.current.total).toBe(101);
    expect([...renderedTotals]).toEqual([0, 101]);
    expect([...result.current.contactsByUid.keys()].sort()).toEqual(relatedUids);
    const lookedUp = requests
      .filter(isLookup)
      .flatMap((url) => url.searchParams.getAll('vcard_uid'));
    expect(lookedUp).toEqual(relatedUids);
  });

  test('are kept when a second page fails', async () => {
    serve((url) => (isLookup(url) ? contactsReply(url) : pageReply(eventsCase, ['old'], url)));
    const { result } = renderHook(() => useLifeEvents('uid-1'));
    await waitFor(() => expect(result.current.contactsByUid.size).toBe(1));

    serve((url) => {
      if (isLookup(url)) return contactsReply(url);
      return url.searchParams.has('cursor')
        ? failure('page two down')
        : pageReply(eventsCase, ids('new', 101), url);
    });
    await act(async () => {
      await result.current.refresh();
    });

    expect(result.current.error).toBe('page two down');
    expect(result.current.total).toBe(1);
    expect([...result.current.contactsByUid.keys()]).toEqual(['uid-of-old']);
  });

  test('ignore the contacts of an older refresh that arrive last', async () => {
    serve((url) => pageReply(eventsCase, [], url));
    const { result } = renderHook(() => useLifeEvents('uid-1'));
    await waitFor(() => expect(result.current.loading).toBe(false));

    let release!: () => void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    let lookupStarted = false;
    serve(async (url) => {
      if (!isLookup(url)) return pageReply(eventsCase, ['stale'], url);
      lookupStarted = true;
      await held;
      return contactsReply(url);
    });
    let older!: Promise<void>;
    act(() => {
      older = result.current.refresh();
    });
    await waitFor(() => expect(lookupStarted).toBe(true));

    serve((url) => (isLookup(url) ? contactsReply(url) : pageReply(eventsCase, ['new'], url)));
    await act(async () => {
      await result.current.refresh();
    });
    await act(async () => {
      release();
      await older;
    });

    expect(result.current.events.map((e) => e.id)).toEqual(['new']);
    expect(result.current.total).toBe(1);
    expect([...result.current.contactsByUid.keys()]).toEqual(['uid-of-new']);
  });
});
