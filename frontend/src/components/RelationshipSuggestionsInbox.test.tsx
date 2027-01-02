import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import RelationshipSuggestionsInbox from './RelationshipSuggestionsInbox';

afterEach(cleanup);

const edge = {
  id: 'edge-1',
  source_id: 'alice-uid',
  target_id: 'bob-uid',
  type: 'parent_of',
  directional: true,
  source: 'graph-inferred',
  confidence: 0.7,
  status: 'suggested',
  sensitivity: 'normal',
  created_at: '2026-08-15T00:00:00Z',
  updated_at: '2026-08-15T00:00:00Z',
};

const contactsPayload = {
  ok: true,
  json: async () => ({
    contacts: [
      { id: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Anderson' },
      { id: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' },
    ],
  }),
};

function stubFetch(edges: unknown[], acceptCalls: { method: string; url: string }[] = []) {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation((url: string, init?: RequestInit) => {
      const method = init?.method || 'GET';
      const acceptResult = { ok: true, json: async () => ({}) };
      const listResult = {
        ok: true,
        json: async () => ({
          relationship_edges: edges,
          total: edges.length,
          next_cursor: '',
          limit: 100,
        }),
      };
      if (method === 'GET' && String(url).includes('/relationship-edges')) {
        return Promise.resolve(listResult);
      }
      if (method === 'GET') {
        return Promise.resolve(contactsPayload);
      }
      if (method === 'PATCH' || method === 'DELETE') {
        acceptCalls.push({ method, url: String(url) });
        return Promise.resolve(acceptResult);
      }
      return Promise.resolve(listResult);
    }),
  );
}

test('renders the global suggestion inbox with both endpoint names and the relation label', async () => {
  stubFetch([edge]);
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  expect(await screen.findByText(/Alice Anderson · Parent · Bob Brown/)).toBeInTheDocument();
  expect(screen.getByText('Suggested')).toBeInTheDocument();
  vi.unstubAllGlobals();
});

test('shows the empty state when there are no pending suggestions', async () => {
  stubFetch([]);
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  expect(await screen.findByText('No new relationship suggestions right now.')).toBeInTheDocument();
  vi.unstubAllGlobals();
});

test('accept calls the accept endpoint', async () => {
  const acceptCalls: { method: string; url: string }[] = [];
  stubFetch([edge], acceptCalls);
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  const acceptButton = await screen.findByRole('button', { name: /^Accept\b/ });
  acceptButton.click();

  await waitFor(() => {
    expect(acceptCalls).toContainEqual({
      method: 'PATCH',
      url: expect.stringContaining('/relationship-edges/edge-1/accept'),
    });
  });
  vi.unstubAllGlobals();
});

test('reject calls the delete endpoint (reject is DELETE)', async () => {
  const rejectCalls: { method: string; url: string }[] = [];
  stubFetch([edge], rejectCalls);
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  const rejectButton = await screen.findByRole('button', { name: /^Reject\b/ });
  rejectButton.click();

  await waitFor(() => {
    expect(rejectCalls).toContainEqual({
      method: 'DELETE',
      url: expect.stringContaining('/relationship-edges/edge-1'),
    });
  });
  vi.unstubAllGlobals();
});

test('surfaces a load error instead of an empty inbox', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('suggestions endpoint down')));
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  expect(await screen.findByText('Could not load suggestions.')).toBeInTheDocument();
  vi.unstubAllGlobals();
});

test('treats a response without a relationship_edges key as empty', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, json: async () => ({ total: 0 }) }));
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  expect(await screen.findByText('No new relationship suggestions right now.')).toBeInTheDocument();
  vi.unstubAllGlobals();
});

test('falls back to an unknown-contact label when a referenced contact is missing', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockImplementation((url: string) => {
      if (String(url).includes('/relationship-edges')) {
        return Promise.resolve({
          ok: true,
          json: async () => ({
            relationship_edges: [{ ...edge, source_id: 'ghost-uid' }],
            total: 1,
            next_cursor: '',
            limit: 100,
          }),
        });
      }
      return Promise.resolve({ ok: true, json: async () => ({ contacts: [] }) });
    }),
  );
  render(<RelationshipSuggestionsInbox loadKey={0} />);

  expect(await screen.findByText(/Unknown contact/)).toBeInTheDocument();
  vi.unstubAllGlobals();
});

// Issue #4531: the server returns at most 100 suggestions per page.
describe('more than one page of suggestions (#4531)', () => {
  beforeEach(() => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  function names(prefix: string, count: number): string[] {
    return Array.from({ length: count }, (_, i) => `${prefix}${String(i + 1).padStart(3, '0')}`);
  }

  // Serves one suggestion per name, 100 a page; returns the list requests.
  function servePages(people: string[], { failPageTwo = false } = {}): URL[] {
    const listRequests: URL[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = new URL(input, 'http://localhost');
        if (!url.pathname.endsWith('/relationship-edges')) {
          const contacts = url.searchParams
            .getAll('vcard_uid')
            .map((uid, i) => ({ id: i + 1, uid, firstname: uid, lastname: '' }));
          return { ok: true, status: 200, json: async () => ({ contacts }) };
        }
        listRequests.push(url);
        const start = Number(url.searchParams.get('cursor') ?? 0);
        if (start > 0 && failPageTwo) {
          return { ok: false, status: 500, json: async () => ({ error: 'page two down' }) };
        }
        const end = start + 100;
        return {
          ok: true,
          status: 200,
          json: async () => ({
            relationship_edges: people
              .slice(start, end)
              .map((name) => ({ ...edge, id: `edge-${name}`, source_id: name, target_id: 'Bob' })),
            total: people.length,
            next_cursor: end < people.length ? String(end) : '',
            limit: 100,
          }),
        };
      }),
    );
    return listRequests;
  }

  const shownRows = () => screen.queryAllByText(/ · Parent · /).map((row) => row.textContent);
  const rowsOf = (people: string[]) => people.map((name) => `${name} · Parent · Bob`);

  test('lists and names every suggestion, in the order of the server', async () => {
    const people = names('Person', 101);
    const listRequests = servePages(people);
    render(<RelationshipSuggestionsInbox loadKey={0} />);

    await screen.findByText('Person001 · Parent · Bob');
    expect(shownRows()).toEqual(rowsOf(people));
    expect(listRequests.map((url) => url.searchParams.get('cursor'))).toEqual([null, '100']);
    for (const url of listRequests) {
      expect(url.searchParams.get('status')).toBe('suggested');
      expect(url.searchParams.get('limit')).toBe('100');
    }
  });

  test('shows the load error and no partial list when the second page fails', async () => {
    servePages(names('Person', 101), { failPageTwo: true });
    render(<RelationshipSuggestionsInbox loadKey={0} />);

    // Only rendered once the load has settled.
    await screen.findByText('Suggested relationships');
    await waitFor(() => expect(screen.queryByText('Loading…')).toBeNull());
    expect(shownRows()).toEqual([]);
    expect(screen.getByText('Could not load suggestions.')).toBeInTheDocument();
  });

  test('keeps the list shown when the second page of a refresh fails', async () => {
    servePages(['Alice', 'Carol']);
    render(<RelationshipSuggestionsInbox loadKey={0} />);
    await screen.findByText('Alice · Parent · Bob');

    const listRequests = servePages(names('Person', 101), { failPageTwo: true });
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(listRequests.length).toBeGreaterThan(0));
    await waitFor(() => expect(screen.queryByText('Loading…')).toBeNull());

    expect(shownRows()).toEqual(rowsOf(['Alice', 'Carol']));
    expect(screen.getByText('Could not load suggestions.')).toBeInTheDocument();
  });

  test('makes exactly one list request for 100 suggestions', async () => {
    const listRequests = servePages(names('Person', 100));
    render(<RelationshipSuggestionsInbox loadKey={0} />);

    await screen.findByText('Person100 · Parent · Bob');
    expect(shownRows()).toHaveLength(100);
    expect(listRequests).toHaveLength(1);
  });
});

test('ignores the names of a superseded load that arrive last', async () => {
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  let listCount = 0;
  let olderLookupStarted = false;
  let olderLookupDone = false;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
      if (url.pathname.endsWith('/relationship-edges')) {
        const name = ++listCount === 1 ? 'Older' : 'Newer';
        return {
          ok: true,
          status: 200,
          json: async () => ({
            relationship_edges: [{ ...edge, source_id: name, target_id: name }],
            next_cursor: '',
          }),
        };
      }
      const uids = url.searchParams.getAll('vcard_uid');
      const older = uids.includes('Older');
      if (older) {
        olderLookupStarted = true;
        await held;
      }
      return {
        ok: true,
        status: 200,
        json: async () => {
          if (older) olderLookupDone = true;
          return {
            contacts: uids.map((uid, i) => ({ id: i + 1, uid, firstname: uid, lastname: '' })),
          };
        },
      };
    }),
  );

  const { rerender } = render(<RelationshipSuggestionsInbox loadKey={0} />);
  await waitFor(() => expect(olderLookupStarted).toBe(true));
  rerender(<RelationshipSuggestionsInbox loadKey={1} />);
  await screen.findByText('Newer · Parent · Newer');

  await act(async () => {
    release();
    await waitFor(() => expect(olderLookupDone).toBe(true));
    await new Promise((resolve) => setTimeout(resolve, 0));
  });

  expect(screen.getByText('Newer · Parent · Newer')).toBeInTheDocument();
  vi.unstubAllGlobals();
});

test.each([
  ['accept', /^Accept\b/],
  ['reject', /^Reject\b/],
])('a failed %s returns focus to its button', async (_name, label) => {
  const request = deferred<never>();
  stubFetch([edge]);
  const read = globalThis.fetch;
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) =>
      (init?.method ?? 'GET') === 'GET' ? read(url, init) : request.promise,
    ),
  );
  const errors = silenceAppConsoleErrors();
  render(<RelationshipSuggestionsInbox loadKey={0} />);
  const button = await screen.findByRole('button', { name: label });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
  errors.mockRestore();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});
