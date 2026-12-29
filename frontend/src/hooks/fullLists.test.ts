// Issue #4491: the server caps every list page at 100, whatever `limit` asks
// for, so a hook that needs the whole list must follow `next_cursor`. These
// tests stub `fetch`, not the API modules, so they hold for any split between
// the hooks and src/api.
import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { useCircles } from './useCircles';
import { useHouseholds } from './useHouseholds';
import { usePreferences } from './usePreferences';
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
  useList: () => ListView;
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
    useList: () => {
      const { preferences, loading, error, refresh } = usePreferences('uid-1');
      return { items: preferences, memberships: null, loading, error, refresh };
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
    [c.itemsKey]: page.map((id) => ({ id, name: id })),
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

function serve(respond: (url: URL) => Reply | Promise<Reply>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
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
    serve((url) => pageReply(c, all, url));

    const renderedCounts = new Set<number>();
    const { result } = renderHook(() => {
      const view = c.useList();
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
    serve((url) => pageReply(c, before, url));
    const { result } = renderHook(() => c.useList());
    await waitFor(() => expect(result.current.items).toHaveLength(2));

    const after = ids('new', 101);
    serve((url) =>
      url.searchParams.has('cursor') ? failure('page two down') : pageReply(c, after, url),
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
    serve((url) => pageReply(c, all, url));

    const { result } = renderHook(() => c.useList());
    await waitFor(() => expect(result.current.loading).toBe(false));

    expect(result.current.items).toHaveLength(100);
    expect(requests).toHaveLength(1);
  });

  // The first refresh is held open until the second has finished.
  async function overtakenRefresh(lateReply: (url: URL) => Reply) {
    const newest = ids('newest', 2);
    serve((url) => pageReply(c, [], url));
    const { result } = renderHook(() => c.useList());
    await waitFor(() => expect(result.current.loading).toBe(false));

    let release!: () => void;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    serve(async (url) => {
      await held;
      return lateReply(url);
    });
    let older!: Promise<void>;
    act(() => {
      older = result.current.refresh();
    });
    serve((url) => pageReply(c, newest, url));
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

test('usePreferences ignores a late answer for the contact shown before (#4491)', async () => {
  const preferences = cases[3];
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  serve(async (url) => {
    const entity = url.searchParams.get('entity_id');
    if (entity === 'uid-a') await held;
    return pageReply(preferences, [`preference-of-${entity}`], url);
  });

  const { result, rerender } = renderHook(({ uid }) => usePreferences(uid), {
    initialProps: { uid: 'uid-a' },
  });
  rerender({ uid: 'uid-b' });
  await waitFor(() =>
    expect(result.current.preferences.map((p) => p.id)).toEqual(['preference-of-uid-b']),
  );

  await act(async () => {
    release();
    await held;
    // Let the late answer run through the hook.
    await new Promise((resolve) => setTimeout(resolve, 0));
  });

  expect(result.current.preferences.map((p) => p.id)).toEqual(['preference-of-uid-b']);
});
