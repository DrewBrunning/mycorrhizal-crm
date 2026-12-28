import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { type ReactNode, useState } from 'react';
import { MemoryRouter, useNavigate } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import './i18n/config';
import ActivitiesPage from './ActivitiesPage';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { DateFormatProvider } from './DateFormatProvider';
import { pickDate } from './testSupport/dateField';
import { useTimeZone } from './testSupport/timeZone';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

interface RouteHandler {
  method?: string;
  status?: number;
  body?: unknown;
}

interface Call {
  url: string;
  method: string;
  body?: unknown;
  headers?: Record<string, string>;
}

// Route-based fetch mock: unlike a flat url->response map, this page needs
// per-method responses on the same URL (GET /activities for the list vs.
// PUT/DELETE /activities/:id for edit/delete) and a recorded call log to
// assert on query params (cursor, search, fromDate/toDate) and request bodies.
function mockFetchRoutes(
  callerRoutes: Array<{ pattern: string; handler: RouteHandler | RouteHandler[] }>,
) {
  // GeoPulse is an optional integration: the page gates "Log from location
  // history" on GET /geopulse/config. Tests get a configured connection unless
  // they route their own answer (listed first, so it wins).
  const routes = [
    ...callerRoutes,
    {
      pattern: '/geopulse/config',
      handler: { body: { base_url: 'https://gp.example', has_api_key: true } },
    },
    // Activity image galleries are loaded per activity; the list fixture has
    // none, so every gallery resolves to an empty array.
    { pattern: '/images', handler: { body: { images: [], total: 0 } } },
  ];
  const calls: Call[] = [];
  const callCounts = new Map<string, number>();
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: RequestInit) => {
      const method = (options?.method || 'GET').toUpperCase();
      calls.push({
        url,
        method,
        body: options?.body ? JSON.parse(options.body as string) : undefined,
        headers: options?.headers as Record<string, string> | undefined,
      });
      for (const { pattern, handler } of routes) {
        if (!url.includes(pattern)) continue;
        const handlers = Array.isArray(handler) ? handler : [handler];
        const matching = handlers.filter((h) => !h.method || h.method === method);
        if (matching.length === 0) continue;
        const key = `${method} ${pattern}`;
        const idx = callCounts.get(key) || 0;
        callCounts.set(key, idx + 1);
        const h = matching[Math.min(idx, matching.length - 1)];
        const status = h.status ?? 200;
        return {
          ok: status >= 200 && status < 300,
          status,
          statusText: `status ${status}`,
          json: async () => h.body ?? {},
        };
      }
      throw new Error(`unexpected fetch: ${method} ${url}`);
    }),
  );
  return calls;
}

function renderPage(url = '/', extra?: ReactNode) {
  return render(
    <MemoryRouter initialEntries={[url]}>
      <AnnouncerProvider>
        <DateFormatProvider>
          <ActivitiesPage />
          {extra}
        </DateFormatProvider>
      </AnnouncerProvider>
    </MemoryRouter>,
  );
}

function NavControls() {
  const navigate = useNavigate();
  return (
    <>
      <button type="button" onClick={() => void navigate('/activities')}>
        Navigate to activities
      </button>
      <button type="button" onClick={() => void navigate('/activities?search=tea')}>
        Navigate to tea
      </button>
    </>
  );
}

function RerenderControl() {
  const [, setTick] = useState(0);
  return (
    <button type="button" onClick={() => setTick((value) => value + 1)}>
      Rerender page
    </button>
  );
}

// #3164: the no-filter empty state explains the page and repeats its create action.
const NO_ACTIVITIES =
  'No activities yet. Activities log the time you spend with people — a call, a visit, a meal — so you can see when you last caught up.';

const emptyContactsPage = () => ({ contacts: [], next_cursor: '', limit: 25, total: 0 });

function activity(overrides: Record<string, unknown> = {}) {
  return {
    ID: 1,
    revision: 5,
    title: 'Coffee catch-up',
    description: 'Long overdue',
    location: 'Downtown Cafe',
    date: '2026-01-05T00:00:00Z',
    CreatedAt: '2026-01-01T00:00:00Z',
    UpdatedAt: '2026-01-01T00:00:00Z',
    contacts: [{ ID: 5, firstname: 'Bob', lastname: 'Jones' }],
    ...overrides,
  };
}

test('the initial fetch requests contacts included at the page size', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getByText(NO_ACTIVITIES)).toBeDefined();
  });

  const listCall = calls.find((c) => c.method === 'GET' && c.url.includes('/activities?'));
  expect(listCall?.url).toContain('limit=25');
  expect(listCall?.url).toContain('include=contacts');
  // #2360: the page lists by the activity's own date, not last-modified.
  expect(listCall?.url).toContain('sort=date');
});

test('explains that activities record things that already happened', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);

  renderPage();

  expect(
    await screen.findByText(
      "Activities are things that already happened — a call, a coffee, a message. Log them here to keep each contact's history complete.",
    ),
  ).toBeInTheDocument();
});

test('typing a search term debounces before issuing a new request', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
  ]);

  renderPage();
  await waitFor(() => {
    expect(screen.getByText('Coffee catch-up')).toBeDefined();
  });
  // Count only activity-list requests: each row's image gallery and the
  // GeoPulse config load on their own schedule, and under a slow run (Stryker's
  // instrumented dry run, #2382) the gallery's request can land after the row
  // renders, during the change event below.
  const listRequests = () =>
    calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?')).length;
  const listRequestsBeforeTyping = listRequests();

  fireEvent.change(screen.getByLabelText('Search activities...'), {
    target: { value: 'Coffee' },
  });

  // The 400ms debounce hasn't elapsed yet -- no new list request should have
  // gone out synchronously off the keystroke.
  expect(listRequests()).toBe(listRequestsBeforeTyping);

  await waitFor(
    () => {
      expect(calls.some((c) => c.url.includes('search=Coffee'))).toBe(true);
    },
    { timeout: 2000 },
  );
});

test('from/to date filters are sent as fromDate/toDate query params', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());

  await pickDate('From', '2026-01-01');
  await pickDate('To', '2026-01-31');

  await waitFor(() => {
    expect(
      calls.some(
        (c) => c.url.includes('fromDate=2026-01-01') && c.url.includes('toDate=2026-01-31'),
      ),
    ).toBe(true);
  });

  // hasFilters is now true, so an empty result renders the filtered-empty copy.
  await waitFor(() => {
    expect(screen.getByText('No activities match your filters')).toBeDefined();
  });
});

test('Load more appends the next cursor page without dropping the first page', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: [
        {
          body: {
            activities: [activity({ ID: 1, title: 'First' })],
            next_cursor: 'cursor-abc',
            limit: 25,
          },
        },
        {
          body: {
            activities: [activity({ ID: 2, title: 'Second' })],
            next_cursor: '',
            limit: 25,
          },
        },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('First')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Load more' }));

  await waitFor(() => {
    expect(screen.getByText('Second')).toBeDefined();
  });
  // Both pages are visible -- loadMore appends rather than replaces.
  expect(screen.getByText('First')).toBeDefined();

  const loadMoreCall = calls
    .filter((c) => c.method === 'GET' && c.url.includes('/activities?'))
    .at(-1);
  expect(loadMoreCall?.url).toContain('cursor=cursor-abc');

  // The button disappears once next_cursor comes back empty.
  expect(screen.queryByRole('button', { name: 'Load more' })).toBeNull();
});

test('handleAddActivity creates the activity, closes the dialog, and refetches', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [], next_cursor: '', limit: 25 } },
    },
    {
      pattern: '/activities',
      handler: {
        method: 'POST',
        status: 201,
        body: activity({ ID: 9, title: 'New Meetup' }),
      },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());
  const fetchCountBeforeCreate = calls.filter((c) => c.method === 'GET').length;

  fireEvent.click(screen.getAllByRole('button', { name: 'Add activity' })[0]);
  await waitFor(() => expect(screen.getByLabelText('Title *')).toBeDefined());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'New Meetup' } });
  fireEvent.change(screen.getByLabelText('Date *'), { target: { value: '2026-02-01' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(calls.some((c) => c.method === 'POST' && c.url.includes('/activities'))).toBe(true);
  });
  const createCall = calls.find((c) => c.method === 'POST');
  expect(createCall?.body).toMatchObject({ title: 'New Meetup' });

  // Dialog closes.
  await waitFor(() => {
    expect(screen.queryByLabelText('Title *')).toBeNull();
  });

  // refetch() ran: a new GET beyond the initial load.
  const fetchCountAfterCreate = calls.filter((c) => c.method === 'GET').length;
  expect(fetchCountAfterCreate).toBeGreaterThan(fetchCountBeforeCreate);
});

test('Log from location history opens the GeoPulse dialog and a confirmed stay refreshes the list', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    {
      pattern: '/geopulse/suggestions',
      handler: {
        body: {
          date: '2026-09-20',
          suggestions: [
            {
              stay_id: 7,
              external_ref: 'geopulse:stay:7',
              location: 'Cafe Nero',
              city: 'Leeds',
              country: 'UK',
              latitude: 53.8,
              longitude: -1.55,
              timestamp: '2026-09-20T14:00:00Z',
              duration_seconds: 1800,
              photos: [],
              photos_unavailable: false,
            },
          ],
        },
      },
    },
    {
      pattern: '/activities',
      handler: {
        method: 'POST',
        body: { message: 'Activity created successfully', activity: activity({ ID: 9 }) },
      },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());
  const getsBefore = calls.filter(
    (c) => c.method === 'GET' && c.url.includes('/activities?'),
  ).length;

  fireEvent.click(screen.getByRole('button', { name: 'Log from location history' }));
  expect(await screen.findByText('Log activity from location history')).toBeDefined();

  fireEvent.change(screen.getByLabelText('Date'), { target: { value: '2026-09-20' } });
  fireEvent.click(screen.getByRole('button', { name: 'Look up' }));
  fireEvent.click(await screen.findByRole('button', { name: /^Log activity at / }));

  fireEvent.change(await screen.findByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
  expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({
    title: 'Coffee',
    location: 'Cafe Nero',
    external_ref: 'geopulse:stay:7',
  });
  // The page list was refetched after the confirm.
  await waitFor(() =>
    expect(
      calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?')).length,
    ).toBeGreaterThan(getsBefore),
  );

  // Closing the location dialog hides it.
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByText('Log activity from location history')).toBeNull());
});

async function settleGeoPulseConfigProbe(calls: Call[]) {
  await waitFor(() => expect(calls.some((c) => c.url.includes('/geopulse/config'))).toBe(true));
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
}

test('with GeoPulse configured, "Log from location history" is shown', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  expect(await screen.findByRole('button', { name: 'Log from location history' })).toBeDefined();
});

test('with GeoPulse not configured, "Log from location history" is hidden but Add activity stays', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/geopulse/config', handler: { body: { base_url: '', has_api_key: false } } },
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());
  await settleGeoPulseConfigProbe(calls);
  expect(screen.queryByRole('button', { name: 'Log from location history' })).toBeNull();
  expect(screen.getAllByRole('button', { name: 'Add activity' })[0]).toBeDefined();
});

test('when the GeoPulse config fetch fails, "Log from location history" stays hidden', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/geopulse/config', handler: { status: 500, body: { error: 'boom' } } },
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());
  await settleGeoPulseConfigProbe(calls);
  expect(screen.queryByRole('button', { name: 'Log from location history' })).toBeNull();
});

test('the ordinary Add activity button does not open the location dialog', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_ACTIVITIES)).toBeDefined());
  fireEvent.click(screen.getAllByRole('button', { name: 'Add activity' })[0]);

  await waitFor(() => expect(screen.getByLabelText('Title *')).toBeDefined());
  expect(screen.queryByText('Log activity from location history')).toBeNull();
});

test('editing an activity prefills the dialog, fetches all contacts once, and saves the update', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    {
      pattern: '/activities/1',
      handler: { method: 'PUT', body: activity({ title: 'Coffee catch-up (updated)' }) },
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));

  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined();
  });
  // getAllContacts was called exactly once (allContacts started empty).
  expect(calls.filter((c) => c.url.includes('/contacts?')).length).toBe(1);

  const titleInput = screen.getByDisplayValue('Coffee catch-up');
  fireEvent.change(titleInput, { target: { value: 'Coffee catch-up (updated)' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    const putCall = calls.find((c) => c.method === 'PUT');
    expect(putCall).toBeDefined();
    expect(putCall?.body).toMatchObject({ title: 'Coffee catch-up (updated)' });
  });

  await waitFor(() => {
    expect(screen.queryByDisplayValue('Coffee catch-up (updated)')).toBeNull();
  });
});

// #1727/#1778: west of UTC, a date picked in the date input (saved at 00:00Z)
// shows the same calendar day in the list, in the edit form, and after saving.
test('west of UTC an activity date shows the same day in the list and the edit form', async () => {
  // process.env.TZ is read once by V8 at isolate start, so mutating it at
  // runtime is a no-op (testSupport/timeZone.ts documents why).
  const restoreTimeZone = useTimeZone('America/Chicago');
  try {
    const calls = mockFetchRoutes([
      {
        pattern: '/activities?',
        handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
      },
      { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
      { pattern: '/activities/1', handler: { method: 'PUT', body: activity() } },
    ]);

    renderPage();
    // date is 2026-01-05T00:00:00Z: 18:00 on 4 January in Chicago.
    // Both the sm+ date column and the phone caption (#1783) show the calendar day.
    await waitFor(() => expect(screen.getAllByText('05.01.2026')).toHaveLength(2));

    fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
    await waitFor(() => expect(screen.getByLabelText('Date')).toHaveValue('05.01.2026'));

    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => {
      const putCall = calls.find((c) => c.method === 'PUT');
      expect(putCall?.body).toMatchObject({ date: '2026-01-05T00:00:00.000Z' });
    });
  } finally {
    restoreTimeZone();
  }
});

test('saving an edit with a blank title is a no-op guard, not a request', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());

  fireEvent.change(screen.getByDisplayValue('Coffee catch-up'), { target: { value: '   ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(calls.some((c) => c.method === 'PUT')).toBe(false);
  // Dialog remains open.
  expect(screen.getByRole('button', { name: 'Save' })).toBeDefined();
});

test('deleting an activity confirms, calls DELETE, and refetches', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    { pattern: '/activities/1', handler: { method: 'DELETE', status: 204, body: undefined } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() => {
    expect(calls.some((c) => c.method === 'DELETE' && c.url.includes('/activities/1'))).toBe(true);
  });
  expect(confirmSpy).toHaveBeenCalled();

  await waitFor(() => {
    expect(screen.queryByDisplayValue('Coffee catch-up')).toBeNull();
  });
  confirmSpy.mockRestore();
});

// --- ADR 0008: If-Match + 412 conflict dialog ---------------------------------

const staleBody = {
  error: { code: 'PRECONDITION_FAILED', message: 'stale', details: {} },
};

test('saving and deleting an activity send its revision as If-Match', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    {
      pattern: '/activities/1',
      handler: [
        { method: 'PUT', body: activity() },
        { method: 'DELETE', status: 204, body: undefined },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  expect(calls.find((c) => c.method === 'PUT')?.headers?.['If-Match']).toBe('"5"');

  await waitFor(() => expect(screen.queryByDisplayValue('Coffee catch-up')).toBeNull());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
  expect(calls.find((c) => c.method === 'DELETE')?.headers?.['If-Match']).toBe('"5"');
});

test('a 412 on save shows the conflict dialog; Keep editing keeps the edit, Load latest refetches and discards it', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    { pattern: '/activities/1', handler: { method: 'PUT', status: 412, body: staleBody } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Changed elsewhere')).toBeDefined();
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() => expect(screen.queryByText('Changed elsewhere')).toBeNull());
  expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined();

  const listGets = () =>
    calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?')).length;
  const before = listGets();
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Load latest version' }));

  await waitFor(() => expect(screen.queryByDisplayValue('Coffee catch-up')).toBeNull());
  await waitFor(() => expect(listGets()).toBeGreaterThan(before));
});

test('a 412 on delete shows the conflict dialog and keeps the edit open', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    { pattern: '/activities/1', handler: { method: 'DELETE', status: 412, body: staleBody } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(await screen.findByText('Changed elsewhere')).toBeDefined();
  expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined();
});

test('a non-412 failure on save or delete logs and shows no conflict dialog', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const consoleError = silenceAppConsoleErrors();
  const failure = { error: { code: 'INTERNAL', message: 'boom' } };
  mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: { body: { activities: [activity()], next_cursor: '', limit: 25 } },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    {
      pattern: '/activities/1',
      handler: [
        { method: 'PUT', status: 500, body: failure },
        { method: 'DELETE', status: 500, body: failure },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(consoleError).toHaveBeenCalledWith('Failed to update activity:', expect.anything()),
  );
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() =>
    expect(consoleError).toHaveBeenCalledWith('Failed to delete activity:', expect.anything()),
  );
  expect(screen.queryByText('Changed elsewhere')).toBeNull();
});

test('an activity without a title renders its description without a title line', async () => {
  mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: {
        body: {
          activities: [activity({ title: '', description: 'No title here' })],
          next_cursor: '',
          limit: 25,
        },
      },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('No title here')).toBeDefined());
  expect(screen.queryByText('Coffee catch-up')).toBeNull();
});

// #2920 item 4: the pseudo-locale pass exempts only text the user typed, so a
// populated row must mark its title, description, location and contact chips,
// and an empty list must mark nothing.
test('the empty list marks no text as user content', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);

  const { container } = renderPage();
  expect(await screen.findByText(NO_ACTIVITIES)).toBeInTheDocument();
  expect(container.querySelectorAll('[data-user-content]')).toHaveLength(0);
});

test('a populated row marks user-entered fields, including an omitted description', async () => {
  mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: {
        body: {
          activities: [
            activity(),
            // `description` omitted (not just empty) takes the `?? ''` arm and
            // renders an empty MarkdownText inside the marked box.
            activity({
              ID: 2,
              title: 'Walk in the park',
              description: undefined,
              location: '',
              contacts: [],
            }),
          ],
          next_cursor: '',
          limit: 25,
        },
      },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeInTheDocument());

  expect(screen.getByText('Coffee catch-up')).toHaveAttribute('data-user-content');
  expect(screen.getByText('Long overdue').closest('[data-user-content]')).not.toBeNull();
  expect(screen.getByText(/Downtown Cafe/)).toHaveAttribute('data-user-content');
  expect(screen.getByText('Bob Jones').closest('[data-user-content]')).not.toBeNull();

  // The row with no description still renders, with its title marked and no
  // location chip.
  expect(screen.getByText('Walk in the park')).toHaveAttribute('data-user-content');
  expect(screen.getAllByText(/Downtown Cafe/)).toHaveLength(1);
});

test('saving an activity with no description, location, date or contacts sends the blank fallbacks', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: {
        body: {
          activities: [activity({ description: '', location: '', date: '', contacts: undefined })],
          next_cursor: '',
          limit: 25,
        },
      },
    },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
    { pattern: '/activities/1', handler: { method: 'PUT', body: activity() } },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByText('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: /^Edit activity\b/i }));
  await waitFor(() => expect(screen.getByDisplayValue('Coffee catch-up')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  expect(calls.find((c) => c.method === 'PUT')?.body).toMatchObject({
    description: '',
    location: '',
    contact_ids: [],
  });
});

// Standing shares (ADR 0042, #2292): an activity can be shared from its card;
// the grant names the activity's stable uuid, never its integer id.
test('an activity offers a standing share that targets its uuid', async () => {
  const calls = mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: {
        body: {
          activities: [activity({ uuid: 'act-uuid-1' })],
          next_cursor: '',
          limit: 25,
        },
      },
    },
    { pattern: '/users/directory', handler: { body: { users: [{ id: 2, username: 'bob' }] } } },
    {
      pattern: '/share-grants',
      handler: { method: 'POST', body: { share_grant: { id: 'g1', to_username: 'bob' } } },
    },
  ]);
  renderPage();
  fireEvent.click(await screen.findByRole('button', { name: 'Share activity Coffee catch-up' }));
  expect(await screen.findByRole('dialog', { name: 'Share this activity' })).toBeInTheDocument();
  const input = await screen.findByRole('combobox', { name: 'Recipient' });
  fireEvent.keyDown(input, { key: 'ArrowDown' });
  fireEvent.click(await screen.findByRole('option', { name: 'bob' }));
  fireEvent.click(screen.getByRole('button', { name: 'Share' }));
  await waitFor(() => expect(calls.some((c) => c.method === 'POST')).toBe(true));
  const post = calls.find((c) => c.method === 'POST' && c.url.includes('/share-grants'));
  expect(post?.body).toEqual({
    to_user_id: 2,
    entity_type: 'activity',
    entity_id: 'act-uuid-1',
  });
});

// #2174: the global search links activity hits here with ?search=<query>.
test('the search query parameter prefills the search box and filters the list', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);
  renderPage('/activities?search=lunch');

  expect(await screen.findByDisplayValue('lunch')).toBeDefined();
  await waitFor(() => {
    const listCall = calls.find((c) => c.method === 'GET' && c.url.includes('/activities?'));
    expect(listCall?.url).toContain('search=lunch');
  });
});

// #4144: the URL's search value drives the field and list query after mount.
test('clearing the URL search clears the field and the next request omits search (#4144)', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);
  renderPage('/activities?search=fair', <NavControls />);

  expect(await screen.findByDisplayValue('fair')).toBeDefined();
  const listCalls = () => calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?'));
  await waitFor(() => expect(listCalls().some((c) => c.url.includes('search=fair'))).toBe(true));

  const before = listCalls().length;
  fireEvent.click(screen.getByRole('button', { name: 'Navigate to activities' }));

  await waitFor(() => expect(screen.getByLabelText('Search activities...')).toHaveValue(''));
  await waitFor(() => {
    const latest = listCalls().at(-1);
    expect(latest).toBeDefined();
    expect(new URL(latest?.url as string, 'http://x').searchParams.has('search')).toBe(false);
  });
  const after = listCalls().slice(before);
  expect(after.length).toBeGreaterThan(0);
  for (const call of after) {
    expect(new URL(call.url, 'http://x').searchParams.get('search')).toBeNull();
  }
});

test('changing the URL search between deep-links updates the field and request (#4144)', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);
  renderPage('/activities?search=fair', <NavControls />);

  expect(await screen.findByDisplayValue('fair')).toBeDefined();
  const listCalls = () => calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?'));
  await waitFor(() => expect(listCalls().some((c) => c.url.includes('search=fair'))).toBe(true));

  const before = listCalls().length;
  fireEvent.click(screen.getByRole('button', { name: 'Navigate to tea' }));

  await waitFor(() => expect(screen.getByLabelText('Search activities...')).toHaveValue('tea'));
  await waitFor(() => {
    const latest = listCalls().at(-1);
    expect(new URL(latest?.url as string, 'http://x').searchParams.get('search')).toBe('tea');
  });
  const after = listCalls().slice(before);
  expect(after.length).toBeGreaterThan(0);
  for (const call of after) {
    expect(new URL(call.url, 'http://x').searchParams.get('search')).toBe('tea');
  }
});

test('typing still filters after the debounce and is not reset by a re-render (#4144)', async () => {
  const calls = mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);
  renderPage('/activities', <RerenderControl />);
  const listCalls = () => calls.filter((c) => c.method === 'GET' && c.url.includes('/activities?'));
  await waitFor(() => expect(listCalls().length).toBeGreaterThan(0));
  const before = listCalls().length;

  fireEvent.change(screen.getByLabelText('Search activities...'), { target: { value: 'Coffee' } });
  expect(listCalls()).toHaveLength(before);

  await waitFor(
    () => {
      expect(listCalls().some((c) => c.url.includes('search=Coffee'))).toBe(true);
    },
    { timeout: 2000 },
  );

  fireEvent.click(screen.getByRole('button', { name: 'Rerender page' }));
  expect(screen.getByLabelText('Search activities...')).toHaveValue('Coffee');
});

// #2920: two activities with the same title gave every row action the same
// accessible name ("Edit activity Coffee", "Share activity Coffee", "Add
// photos"). Each row's actions are described by that row's own date.
test('same-titled activities: each row action is described by its own date (#2920)', async () => {
  mockFetchRoutes([
    {
      pattern: '/activities?',
      handler: {
        body: {
          activities: [
            activity({ ID: 1, uuid: 'a-1', title: 'Coffee', date: '2026-01-05T00:00:00Z' }),
            activity({ ID: 2, uuid: 'a-2', title: 'Coffee', date: '2026-02-07T00:00:00Z' }),
          ],
          next_cursor: '',
          limit: 25,
        },
      },
    },
  ]);
  renderPage();
  await waitFor(() => expect(screen.getAllByText('Coffee')).toHaveLength(2));
  await waitFor(() =>
    expect(screen.getAllByRole('button', { name: 'Add photos' })).toHaveLength(2),
  );

  for (const name of ['Edit activity Coffee', 'Share activity Coffee', 'Add photos']) {
    const [first, second] = screen.getAllByRole('button', { name });
    const a = first.getAttribute('aria-describedby') ? computeDescription(first) : '';
    const b = second.getAttribute('aria-describedby') ? computeDescription(second) : '';
    expect(a, name).not.toBe('');
    expect(b, name).not.toBe('');
    expect(a, name).not.toBe(b);
  }
});

function computeDescription(el: HTMLElement): string {
  return (el.getAttribute('aria-describedby') ?? '')
    .split(/\s+/)
    .map((id) => document.getElementById(id)?.textContent?.trim() ?? '')
    .join(' ')
    .trim();
}

// #3164: an empty collection says what the page is for and offers a first
// activity; the filtered-empty state stays a plain sentence.
test('the empty activities state explains the page and its button opens the add dialog', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
    { pattern: '/contacts?', handler: { body: emptyContactsPage() } },
  ]);
  renderPage();

  const empty = await screen.findByTestId('activities-empty');
  expect(within(empty).getByText(NO_ACTIVITIES)).toBeDefined();
  fireEvent.click(within(empty).getByRole('button', { name: 'Log your first activity' }));
  await waitFor(() => expect(screen.getByLabelText('Title *')).toBeDefined());
});

test('the filtered-empty activities state offers no add button', async () => {
  mockFetchRoutes([
    { pattern: '/activities?', handler: { body: { activities: [], next_cursor: '', limit: 25 } } },
  ]);
  renderPage();
  await screen.findByTestId('activities-empty');

  fireEvent.change(screen.getByLabelText('Search activities...'), { target: { value: 'zzz' } });
  const empty = await screen.findByText('No activities match your filters');
  expect(screen.getByTestId('activities-empty')).toContainElement(empty);
  expect(within(screen.getByTestId('activities-empty')).queryByRole('button')).toBeNull();
});
