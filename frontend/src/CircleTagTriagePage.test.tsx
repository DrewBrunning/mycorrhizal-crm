import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import CircleTagTriagePage from './CircleTagTriagePage';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import i18n from './i18n/config';

afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
  localStorage.clear();
  vi.unstubAllGlobals();
});

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

interface RouteHandler {
  method?: string;
  status?: number;
  body?: unknown;
}

// A richer fetch mock than the simple substring-match helper used elsewhere:
// this page needs per-method (GET vs POST) and per-status (409 vs generic
// failure) responses against the *same* URL pattern (e.g. POST /circles
// succeeding for one name and 409-ing for another), which a single
// url-keyed map can't express.
function mockFetchRoutes(
  routes: Array<{ pattern: string; handler: RouteHandler | RouteHandler[] }>,
) {
  const callCounts = new Map<string, number>();
  const fetchMock = vi.fn(async (url: string, options?: RequestInit) => {
    const method = (options?.method || 'GET').toUpperCase();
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
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

// The text a locale renders for a key (issue #4438): result rows are asserted
// through their translation key, never as an English literal.
function tr(key: string, options: Record<string, unknown> = {}, lng = 'en'): string {
  return i18n.getFixedT(lng)(key, options);
}

function LocationDisplay() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname}</div>;
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/circle-tag-triage']}>
      <SnackbarProvider>
        <AnnouncerProvider>
          <CircleTagTriagePage />
          <LocationDisplay />
        </AnnouncerProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

// The rows of the Step 2 result list, in order.
function resultRows(): string[] {
  return [...document.querySelectorAll('.MuiPaper-root .MuiPaper-root p')].map(
    (row) => row.textContent ?? '',
  );
}

// Issue #3239: all three steps are listed and exactly one is current.
function expectStepperStep(currentIndex: number) {
  const list = screen.getByRole('list', { name: 'Circle & Tag Triage' });
  const items = within(list).getAllByRole('listitem');
  expect(items).toHaveLength(3);
  const current = items.filter((item) => item.getAttribute('aria-current') === 'step');
  expect(current).toHaveLength(1);
  expect(current[0]).toBe(items[currentIndex]);
}

test('collect sorts legacy circles by contact count descending', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Small', 'Big'] } },
    {
      pattern: 'circle_legacy=Small',
      handler: { body: { contacts: [{ uid: 'c1' }], total: 1 } },
    },
    {
      pattern: 'circle_legacy=Big',
      handler: {
        body: { contacts: [{ uid: 'c2' }, { uid: 'c3' }, { uid: 'c4' }], total: 3 },
      },
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getAllByDisplayValue(/Small|Big/)).toHaveLength(2);
  });

  const nameInputs = screen.getAllByDisplayValue(/Small|Big/) as HTMLInputElement[];
  // Big (3 contacts) sorts before Small (1 contact).
  expect(nameInputs.map((i) => i.value)).toEqual(['Big', 'Small']);
});

test('shows the empty state when there are no legacy circles', async () => {
  mockFetchRoutes([{ pattern: '/contacts/circles?legacy=true', handler: { body: [] } }]);

  renderPage();

  await waitFor(() => {
    expect(
      screen.getByText('No legacy circles found. You may not need this migration.'),
    ).toBeDefined();
  });
});

test('surfaces a collect-level failure as an error alert', async () => {
  mockFetchRoutes([
    {
      pattern: '/contacts/circles?legacy=true',
      handler: { status: 500, body: { error: { code: 'INTERNAL', message: 'boom' } } },
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getByText('boom')).toBeDefined();
  });
});

test('a per-item contact-count lookup failure zeroes that item instead of failing collect', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family', 'Broken'] } },
    {
      pattern: 'circle_legacy=Family',
      handler: { body: { contacts: [{ uid: 'c1' }], total: 1 } },
    },
    {
      pattern: 'circle_legacy=Broken',
      handler: { status: 500, body: { error: { code: 'INTERNAL', message: 'boom' } } },
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getAllByDisplayValue(/Family|Broken/)).toHaveLength(2);
  });

  // Broken has 0 contacts (from the catch branch) and Family has 1, so
  // Family (higher count) sorts first.
  const nameInputs = screen.getAllByDisplayValue(/Family|Broken/) as HTMLInputElement[];
  expect(nameInputs.map((i) => i.value)).toEqual(['Family', 'Broken']);
  // No page-level error banner -- the failure was absorbed per-item.
  expect(screen.queryByText('boom')).toBeNull();
});

test('handleApply treats 409 as already-exists and reports other failures, tracking progress', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family', 'Coworkers'] } },
    {
      pattern: 'circle_legacy=Family',
      handler: { body: { contacts: [], total: 0 } },
    },
    {
      pattern: 'circle_legacy=Coworkers',
      handler: { body: { contacts: [], total: 0 } },
    },
    {
      pattern: '/circles',
      handler: [
        {
          method: 'POST',
          status: 201,
          body: { message: 'ok', circle: { id: 'circle-1', name: 'Family' } },
        },
        {
          method: 'POST',
          status: 409,
          body: { error: { code: 'ALREADY_EXISTS', message: 'circle exists' } },
        },
      ],
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getAllByDisplayValue(/Family|Coworkers/)).toHaveLength(2);
  });
  expectStepperStep(0);

  // Classify "Coworkers" (second, alphabetically-tied so both sort by count 0
  // in original collect order: Family then Coworkers) as a Tag isn't needed --
  // both default to "circle", which is exactly the branch under test (two
  // circle creations: one succeeds, one 409s).
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => {
    expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined();
  });
  expectStepperStep(1);
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  expectStepperStep(2);

  await waitFor(() => {
    expect(screen.getByText('Create organisations and places')).toBeDefined();
  });
  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));

  await waitFor(() => {
    expect(screen.getByText(tr('triage.circleCreated', { name: 'Family' }))).toBeDefined();
  });
  expect(screen.getByText(tr('triage.circleAlreadyExists', { name: 'Coworkers' }))).toBeDefined();
});

test('handleApply reports a non-409 tag-creation failure with the display message, not the raw error', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Diet'] } },
    { pattern: 'circle_legacy=Diet', handler: { body: { contacts: [], total: 0 } } },
    {
      pattern: '/tags',
      handler: {
        method: 'POST',
        status: 500,
        body: { error: { code: 'INTERNAL', message: 'db down' } },
      },
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getByDisplayValue('Diet')).toBeDefined();
  });

  // Reclassify the only item from Circle to Tag.
  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(screen.getByRole('option', { name: 'Tag' }));

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));

  await waitFor(() => expect(screen.getByText('Create organisations and places')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));

  await waitFor(() => {
    expect(
      screen.getByText(tr('triage.tagCreateFailed', { name: 'Diet', error: 'db down' })),
    ).toBeDefined();
  });
});

test('handleAddMembers resolves entities, tolerates 409 on membership, and reports a missing entity', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family', 'Ghost'] } },
    {
      pattern: 'circle_legacy=Family',
      handler: { body: { contacts: [{ uid: 'u1' }, { uid: 'u2' }], total: 2 } },
    },
    {
      pattern: 'circle_legacy=Ghost',
      handler: { body: { contacts: [{ uid: 'u3' }], total: 1 } },
    },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        body: {
          circles: [{ id: 'circle-1', name: 'Family' }],
          total: 1,
          next_cursor: '',
          limit: 200,
        },
      },
    },
    {
      pattern: '/tags?',
      handler: { method: 'GET', body: { tags: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/circles/circle-1/members',
      handler: [
        {
          method: 'POST',
          status: 201,
          body: { id: 1, circle_id: 'circle-1', member_vcard_uid: 'u1' },
        },
        {
          method: 'POST',
          status: 409,
          body: { error: { code: 'ALREADY_EXISTS', message: 'already a member' } },
        },
      ],
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getAllByDisplayValue(/Family|Ghost/)).toHaveLength(2);
  });

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));

  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(
      screen.getByText('Added 1 member to circle "Family" (1 already in the circle)'),
    ).toBeDefined();
  });
  // "Ghost" was classified as a circle but never created, so no matching
  // entity is found by name.
  expect(screen.getByText(tr('triage.circleNotFound', { name: 'Ghost' }))).toBeDefined();
});

// Issue #4118: a tag membership failure must be visible, and the summary must
// report the counts that actually happened instead of the full contact list.
test('handleAddMembers reports a tag failure and counts it in the summary', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Work'] } },
    {
      pattern: 'circle_legacy=Work',
      handler: {
        body: {
          contacts: [
            { uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' },
            { uid: 'u2', firstname: 'Grace', lastname: 'Hopper' },
          ],
          total: 2,
        },
      },
    },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        body: { circles: [], total: 0, next_cursor: '', limit: 200 },
      },
    },
    {
      pattern: '/tags?',
      handler: {
        method: 'GET',
        body: {
          tags: [{ id: 'tag-1', name: 'Work' }],
          total: 1,
          next_cursor: '',
          limit: 200,
        },
      },
    },
    {
      pattern: '/tags/tag-1/contacts',
      handler: [
        {
          method: 'POST',
          status: 201,
          body: { id: 1, tag_id: 'tag-1', contact_vcard_uid: 'u1' },
        },
        {
          method: 'POST',
          status: 500,
          body: { error: { code: 'INTERNAL', message: 'tag add boom' } },
        },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Work')).toBeDefined());

  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(screen.getByRole('option', { name: 'Tag' }));
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(screen.getByText('Tagged 1 contact with "Work" (1 failed)')).toBeDefined();
  });
  expect(
    screen.getByText(
      tr('triage.tagAddFailed', { contact: 'Grace Hopper', name: 'Work', error: 'tag add boom' }),
    ),
  ).toBeDefined();
  expect(screen.queryByText('Tagged 2 contacts with "Work"')).toBeNull();
});

// Issue #4118: a 409 means the contact already has the tag — quiet, and counted
// as already tagged rather than added or failed.
test('handleAddMembers treats a 409 tag membership as already tagged', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Work'] } },
    {
      pattern: 'circle_legacy=Work',
      handler: {
        body: {
          contacts: [{ uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' }],
          total: 1,
        },
      },
    },
    {
      pattern: '/circles?',
      handler: { method: 'GET', body: { circles: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/tags?',
      handler: {
        method: 'GET',
        body: { tags: [{ id: 'tag-1', name: 'Work' }], total: 1, next_cursor: '', limit: 200 },
      },
    },
    {
      pattern: '/tags/tag-1/contacts',
      handler: {
        method: 'POST',
        status: 409,
        body: { error: { code: 'ALREADY_EXISTS', message: 'already tagged' } },
      },
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Work')).toBeDefined());

  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(screen.getByRole('option', { name: 'Tag' }));
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(screen.getByText('Tagged 0 contacts with "Work" (1 already tagged)')).toBeDefined();
  });
  // The summary is the only row: a 409 adds no failure row.
  expect(resultRows()).toHaveLength(1);
});

// Issue #4118: a circle membership failure is surfaced once and counted.
test('handleAddMembers reports a partial circle failure', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family'] } },
    {
      pattern: 'circle_legacy=Family',
      handler: {
        body: {
          contacts: [
            { uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' },
            { uid: 'u2', firstname: 'Grace', lastname: 'Hopper' },
          ],
          total: 2,
        },
      },
    },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        body: {
          circles: [{ id: 'circle-1', name: 'Family' }],
          total: 1,
          next_cursor: '',
          limit: 200,
        },
      },
    },
    {
      pattern: '/tags?',
      handler: { method: 'GET', body: { tags: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/circles/circle-1/members',
      handler: [
        {
          method: 'POST',
          status: 201,
          body: { id: 1, circle_id: 'circle-1', member_vcard_uid: 'u1' },
        },
        {
          method: 'POST',
          status: 500,
          body: { error: { code: 'INTERNAL', message: 'circle add boom' } },
        },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Family')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(screen.getByText('Added 1 member to circle "Family" (1 failed)')).toBeDefined();
  });
  // One failure row plus the summary.
  expect(resultRows()).toHaveLength(2);
  expect(
    screen.getByText(
      tr('triage.circleAddFailed', {
        contact: 'Grace Hopper',
        name: 'Family',
        error: 'circle add boom',
      }),
    ),
  ).toBeDefined();
});

// Issue #4118: the old limit=500 page size was silently capped at 100, so a
// larger legacy circle must be paged through before adding anyone.
test('handleAddMembers adds every contact from a paginated legacy circle', async () => {
  const pageOne = Array.from({ length: 100 }, (_, i) => ({
    uid: `u${i}`,
    firstname: 'Contact',
    lastname: String(i),
  }));
  const pageTwo = Array.from({ length: 50 }, (_, i) => ({
    uid: `u${i + 100}`,
    firstname: 'Contact',
    lastname: String(i + 100),
  }));
  const fetchMock = mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Big'] } },
    {
      pattern: 'circle_legacy=Big',
      handler: [
        { body: { contacts: pageOne, next_cursor: 'page-2' } },
        { body: { contacts: pageTwo, next_cursor: '' } },
        { body: { contacts: pageOne, next_cursor: 'page-2' } },
        { body: { contacts: pageTwo, next_cursor: '' } },
      ],
    },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        body: { circles: [{ id: 'circle-1', name: 'Big' }], total: 1, next_cursor: '', limit: 200 },
      },
    },
    {
      pattern: '/tags?',
      handler: { method: 'GET', body: { tags: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/circles/circle-1/members',
      handler: {
        method: 'POST',
        status: 201,
        body: { id: 1, circle_id: 'circle-1', member_vcard_uid: 'u' },
      },
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Big')).toBeDefined());
  // Step 0's count now reflects every page.
  expect(screen.getByText('150')).toBeDefined();

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(screen.getByText('Added 150 members to circle "Big"')).toBeDefined();
  });
  const memberPosts = fetchMock.mock.calls.filter(([url]) =>
    String(url).includes('/circles/circle-1/members'),
  );
  expect(memberPosts).toHaveLength(150);
});

// Issue #4118: if a later page fails, nothing was added yet for that item.
test('handleAddMembers adds nobody when a later contacts page fails', async () => {
  const fetchMock = mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Work'] } },
    {
      pattern: 'circle_legacy=Work',
      handler: [
        {
          body: {
            contacts: [{ uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' }],
            next_cursor: 'page-2',
          },
        },
        {
          status: 500,
          body: { error: { code: 'INTERNAL', message: 'page two down' } },
        },
        {
          body: {
            contacts: [{ uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' }],
            next_cursor: 'page-2',
          },
        },
        {
          status: 500,
          body: { error: { code: 'INTERNAL', message: 'page two down' } },
        },
      ],
    },
    {
      pattern: '/circles?',
      handler: { method: 'GET', body: { circles: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/tags?',
      handler: {
        method: 'GET',
        body: { tags: [{ id: 'tag-1', name: 'Work' }], total: 1, next_cursor: '', limit: 200 },
      },
    },
    {
      pattern: '/tags/tag-1/contacts',
      handler: {
        method: 'POST',
        status: 201,
        body: { id: 1, tag_id: 'tag-1', contact_vcard_uid: 'u1' },
      },
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Work')).toBeDefined());

  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(screen.getByRole('option', { name: 'Tag' }));
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(
      screen.getByText(tr('triage.tagContactsFailed', { name: 'Work', error: 'page two down' })),
    ).toBeDefined();
  });
  const tagPosts = fetchMock.mock.calls.filter(([url]) =>
    String(url).includes('/tags/tag-1/contacts'),
  );
  expect(tagPosts).toHaveLength(0);
  expect(screen.queryByText(/Tagged \d+ contacts/)).toBeNull();
});

// Issue #4117: Step 2 must stay usable after one action, keeping prior results
// and appending new ones.
test('Step 2 keeps Add members available after Create entities and appends results', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family'] } },
    { pattern: 'circle_legacy=Family', handler: { body: { contacts: [], total: 0 } } },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        body: {
          circles: [{ id: 'circle-1', name: 'Family' }],
          total: 1,
          next_cursor: '',
          limit: 200,
        },
      },
    },
    {
      pattern: '/tags?',
      handler: { method: 'GET', body: { tags: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/circles',
      handler: {
        method: 'POST',
        status: 201,
        body: { message: 'ok', circle: { id: 'circle-1', name: 'Family' } },
      },
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Family')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));
  await waitFor(() =>
    expect(screen.getByText(tr('triage.circleCreated', { name: 'Family' }))).toBeDefined(),
  );

  const addMembers = screen.getByRole('button', { name: 'Add members' });
  expect(addMembers).toBeEnabled();
  fireEvent.click(addMembers);

  await waitFor(() => {
    expect(screen.getByText('Added 0 members to circle "Family"')).toBeDefined();
  });
  expect(screen.getByText(tr('triage.circleCreated', { name: 'Family' }))).toBeDefined();
});

// Issue #4117: Back keeps classifications and edited names, and Done navigates.
test('Step 2 Back preserves edits and Done navigates to /circles', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['OldName'] } },
    { pattern: 'circle_legacy=OldName', handler: { body: { contacts: [], total: 0 } } },
    {
      pattern: '/circles?',
      handler: { method: 'GET', body: { circles: [], total: 0, next_cursor: '', limit: 200 } },
    },
    {
      pattern: '/tags?',
      handler: {
        method: 'GET',
        body: { tags: [{ id: 'tag-1', name: 'Edited' }], total: 1, next_cursor: '', limit: 200 },
      },
    },
  ]);

  renderPage();
  const nameInput = await screen.findByDisplayValue('OldName');
  fireEvent.change(nameInput, { target: { value: 'Edited' } });
  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(screen.getByRole('option', { name: 'Tag' }));

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByText('1 Tag will be created:')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));
  await waitFor(() => {
    expect(screen.getByText('Tagged 0 contacts with "Edited"')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: 'Back' }));
  await waitFor(() => expect(screen.getByText('1 Tag will be created:')).toBeDefined());
  expect(screen.getByText('Edited (0)')).toBeDefined();

  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());
  expect(screen.getByText('Tagged 0 contacts with "Edited"')).toBeDefined();

  fireEvent.click(screen.getByRole('link', { name: 'Done' }));
  await waitFor(() => expect(screen.getByTestId('location').textContent).toBe('/circles'));
});

// Issue #4117: a second Create entities run appends rather than erasing the first.
test('running Create entities twice appends both sets of results', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family'] } },
    { pattern: 'circle_legacy=Family', handler: { body: { contacts: [], total: 0 } } },
    {
      pattern: '/circles',
      handler: [
        {
          method: 'POST',
          status: 500,
          body: { error: { code: 'INTERNAL', message: 'temporary' } },
        },
        {
          method: 'POST',
          status: 201,
          body: { message: 'ok', circle: { id: 'circle-1', name: 'Family' } },
        },
      ],
    },
  ]);

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Family')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));
  await waitFor(() =>
    expect(
      screen.getByText(tr('triage.circleCreateFailed', { name: 'Family', error: 'temporary' })),
    ).toBeDefined(),
  );
  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));
  await waitFor(() =>
    expect(screen.getByText(tr('triage.circleCreated', { name: 'Family' }))).toBeDefined(),
  );
  expect(
    screen.getByText(tr('triage.circleCreateFailed', { name: 'Family', error: 'temporary' })),
  ).toBeDefined();
});

// Issue #4117: all four Step 2 controls are disabled while an action runs.
test('all Step 2 controls are disabled while applying', async () => {
  let releaseCreate: (() => void) | undefined;
  const response = (body: unknown, status = 200) => ({
    ok: status >= 200 && status < 300,
    status,
    statusText: `status ${status}`,
    json: async () => body,
  });
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, options?: RequestInit) => {
      const method = (options?.method || 'GET').toUpperCase();
      if (url.includes('/contacts/circles?legacy=true')) {
        return Promise.resolve(response(['Family']));
      }
      if (url.includes('circle_legacy=Family')) {
        return Promise.resolve(response({ contacts: [], total: 0 }));
      }
      if (url.includes('/circles') && method === 'POST') {
        return new Promise((resolve) => {
          releaseCreate = () =>
            resolve(response({ message: 'ok', circle: { id: 'circle-1', name: 'Family' } }, 201));
        });
      }
      throw new Error(`unexpected fetch: ${method} ${url}`);
    }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Family')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));
  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Create organisations and places' }));

  await waitFor(() => {
    expect(screen.getByRole('button', { name: 'Create organisations and places' })).toBeDisabled();
  });
  expect(screen.getByRole('button', { name: 'Add members' })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Back' })).toBeDisabled();
  expect(screen.getByRole('link', { name: 'Done' })).toHaveAttribute('aria-disabled', 'true');

  releaseCreate?.();
  await waitFor(() =>
    expect(screen.getByText(tr('triage.circleCreated', { name: 'Family' }))).toBeDefined(),
  );
  expect(screen.getByRole('button', { name: 'Create organisations and places' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Add members' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Back' })).toBeEnabled();
  expect(screen.getByRole('link', { name: 'Done' })).not.toHaveAttribute('aria-disabled', 'true');
});

test('handleAddMembers reports a failure resolving circles/tags and stops before any membership calls', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['Family'] } },
    { pattern: 'circle_legacy=Family', handler: { body: { contacts: [], total: 0 } } },
    {
      pattern: '/circles?',
      handler: {
        method: 'GET',
        status: 500,
        body: { error: { code: 'INTERNAL', message: 'listCircles boom' } },
      },
    },
    {
      pattern: '/tags?',
      handler: { method: 'GET', body: { tags: [], total: 0, next_cursor: '', limit: 200 } },
    },
  ]);

  renderPage();

  await waitFor(() => {
    expect(screen.getByDisplayValue('Family')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: 'Next' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));

  await waitFor(() => expect(screen.getByText('Add members')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => {
    expect(
      screen.getByText(tr('triage.fetchEntitiesFailed', { error: 'listCircles boom' })),
    ).toBeDefined();
  });
});

test('stacks the stepper vertically on narrow viewports', async () => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn().mockImplementation((query: string) => ({
      matches: true,
      media: query,
      onchange: null,
      addListener: vi.fn(),
      removeListener: vi.fn(),
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
  mockFetchRoutes([{ pattern: '/contacts/circles?legacy=true', handler: { body: [] } }]);

  renderPage();

  await waitFor(() =>
    expect(
      screen.getByText('No legacy circles found. You may not need this migration.'),
    ).toBeDefined(),
  );
  expect(document.querySelector('.MuiStepper-vertical')).not.toBeNull();
});

// Issue #1790: the page was titled "Circle/Tag Migration" on web while
// Android shipped "Circle & Tag Triage", and its fixed-width table columns
// squeezed the name field down to a truncated "legacy" at 320px.
test('uses the same name as Android and renders the plural summary', async () => {
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['legacy'] } },
    { pattern: 'circle_legacy=legacy', handler: { body: { contacts: [{ uid: 'c1' }], total: 1 } } },
  ]);

  renderPage();

  expect(await screen.findByRole('heading', { name: 'Circle & Tag Triage' })).toBeInTheDocument();
  expect(screen.getByText('1 item — 1 circle, 0 tags, 0 skipped')).toBeInTheDocument();
});

test('stacks each row with a full-width name field on narrow viewports', async () => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn().mockImplementation((query: string) => ({
      matches: true,
      media: query,
      onchange: null,
      addListener: vi.fn(),
      removeListener: vi.fn(),
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })),
  );
  mockFetchRoutes([
    { pattern: '/contacts/circles?legacy=true', handler: { body: ['legacy'] } },
    { pattern: 'circle_legacy=legacy', handler: { body: { contacts: [], total: 2 } } },
  ]);

  renderPage();

  const nameField = await screen.findByLabelText('Name');
  expect(nameField).toHaveValue('legacy');
  // The table (with its 100px/140px fixed columns) is replaced by stacked
  // cards, so the name field is not squeezed into the remainder.
  expect(screen.queryByRole('table')).not.toBeInTheDocument();
});

// Issue #4438: a server like the real one -- pages are clamped to 100 rows
// whatever `limit` asks for, and only `cursor` reaches the rest.
const SERVER_MAX_LIMIT = 100;

function jsonResponse(body: unknown, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: `status ${status}`,
    json: async () => body,
  };
}

function pageOf<T>(rows: T[], params: URLSearchParams) {
  const start = Number(params.get('cursor') || '0');
  const limit = Math.min(Number(params.get('limit') || '25'), SERVER_MAX_LIMIT);
  const end = start + limit;
  return {
    rows: rows.slice(start, end),
    meta: { total: rows.length, next_cursor: end < rows.length ? String(end) : '', limit },
  };
}

interface FakeServerOptions {
  legacy: string[];
  circles?: Array<{ id: string; name: string }>;
  tags?: Array<{ id: string; name: string }>;
  contacts?: Record<string, Array<{ uid: string; firstname?: string; lastname?: string }>>;
  // Return a status to answer with an error, or throw to simulate the network.
  intercept?: (method: string, url: URL, body: unknown) => number | undefined;
}

function stubServer({
  legacy,
  circles = [],
  tags = [],
  contacts = {},
  intercept,
}: FakeServerOptions) {
  const requests: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (rawUrl: string, options?: RequestInit) => {
      const method = (options?.method || 'GET').toUpperCase();
      const url = new URL(rawUrl, 'http://localhost');
      const path = url.pathname.replace(/^.*\/api\/v1/, '');
      const body = typeof options?.body === 'string' ? JSON.parse(options.body) : undefined;
      requests.push(`${method} ${path}`);
      const status = intercept?.(method, url, body);
      if (status !== undefined) {
        const code = status === 409 ? 'ALREADY_EXISTS' : 'INTERNAL';
        return jsonResponse({ error: { code, message: `server ${status}` } }, status);
      }
      if (method === 'POST') return jsonResponse({ message: 'ok' }, 201);
      if (path === '/contacts/circles') return jsonResponse(legacy);
      if (path === '/contacts') {
        const { rows, meta } = pageOf(
          contacts[url.searchParams.get('circle_legacy') ?? ''] ?? [],
          url.searchParams,
        );
        return jsonResponse({ contacts: rows, ...meta });
      }
      if (path === '/circles') {
        const { rows, meta } = pageOf(circles, url.searchParams);
        return jsonResponse({ circles: rows, ...meta });
      }
      if (path === '/tags') {
        const { rows, meta } = pageOf(tags, url.searchParams);
        return jsonResponse({ tags: rows, ...meta });
      }
      throw new Error(`unexpected fetch: ${method} ${rawUrl}`);
    }),
  );
  return requests;
}

// `count` named entities, with [last] as the final one (so past page one).
function manyEntities(kind: string, count: number, last: string) {
  return Array.from({ length: count }, (_, i) => ({
    id: `${kind}-${i + 1}`,
    name: i === count - 1 ? last : `${kind} filler ${i + 1}`,
  }));
}

// Classifies [tagNames] as tags and walks to Step 2, in the active language.
async function goToApply(firstName: string, tagNames: string[] = [], lng = 'en') {
  renderPage();
  await screen.findByDisplayValue(firstName);
  for (const name of tagNames) {
    const row = screen.getByDisplayValue(name).closest('tr') as HTMLElement;
    fireEvent.mouseDown(within(row).getByRole('combobox'));
    fireEvent.click(screen.getByRole('option', { name: tr('triage.classificationTag', {}, lng) }));
    await waitFor(() => expect(screen.queryByRole('listbox')).toBeNull());
  }
  fireEvent.click(screen.getByRole('button', { name: tr('triage.next', {}, lng) }));
  fireEvent.click(await screen.findByRole('button', { name: tr('triage.apply', {}, lng) }));
  await screen.findByRole('button', { name: tr('triage.addMembers', {}, lng) });
}

test('handleAddMembers finds a circle that is past the first page of 100', async () => {
  const requests = stubServer({
    legacy: ['Family'],
    circles: manyEntities('circle', 101, 'Family'),
    contacts: { Family: [{ uid: 'u1' }] },
  });

  await goToApply('Family');
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => expect(resultRows()).toHaveLength(1));
  expect(resultRows()).toEqual([tr('triage.circleSummary', { count: 1, name: 'Family' })]);
  expect(requests).toContain('POST /circles/circle-101/members');
});

test('handleAddMembers finds a tag that is past the second page of 100', async () => {
  const requests = stubServer({
    legacy: ['Work'],
    tags: manyEntities('tag', 201, 'Work'),
    contacts: { Work: [{ uid: 'u1' }] },
  });

  await goToApply('Work', ['Work']);
  fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

  await waitFor(() => expect(resultRows()).toHaveLength(1));
  expect(resultRows()).toEqual([tr('triage.tagSummary', { count: 1, name: 'Work' })]);
  expect(requests).toContain('POST /tags/tag-201/contacts');
});

// A partial list must not be mistaken for the whole one: neither "not found"
// nor a half-done run may follow from a failed page.
test.each(['circles', 'tags'])(
  'handleAddMembers stops with an error when the second page of %s fails',
  async (kind) => {
    const requests = stubServer({
      legacy: ['Family', 'Work'],
      circles: [{ id: 'circle-0', name: 'Family' }, ...manyEntities('circle', 101, 'Last')],
      tags: [{ id: 'tag-0', name: 'Work' }, ...manyEntities('tag', 101, 'Last')],
      contacts: { Family: [{ uid: 'u1' }], Work: [{ uid: 'u2' }] },
      intercept: (method, url) =>
        method === 'GET' &&
        url.pathname.endsWith(`/api/v1/${kind}`) &&
        url.searchParams.get('cursor')
          ? 500
          : undefined,
    });

    await goToApply('Family', ['Work']);
    fireEvent.click(screen.getByRole('button', { name: 'Add members' }));

    await waitFor(() => expect(resultRows().length).toBeGreaterThan(0));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Add members' })).toBeEnabled());
    expect(resultRows()).toEqual([tr('triage.fetchEntitiesFailed', { error: 'server 500' })]);
    expect(requests.filter((r) => r.startsWith('POST'))).toEqual([]);
  },
);

type ExpectedRow = [key: string, options: Record<string, unknown>];

// Untranslated keys fall back to English, so each row must also differ from
// the English rendering of the same key and values.
function expectTranslated(rows: string[], expected: ExpectedRow[], lng: string) {
  expect(rows).toEqual(expected.map(([key, options]) => tr(key, options, lng)));
  for (const [key, options] of expected) {
    // This key is only punctuation around already translated parts.
    if (key === 'triage.memberSummaryWithDetails') continue;
    expect(tr(key, options, lng), key).not.toBe(tr(key, options, 'en'));
  }
}

// Every result row, in every shipped non-English locale. Failures are network
// errors, whose raw text ("TypeError: Failed to fetch") must never be shown.
test.each(['de', 'es', 'fr', 'it', 'nl'])('result rows are translated in %s', async (lng) => {
  await i18n.changeLanguage(lng);
  const names = (kind: string) => [`${kind}-new`, `${kind}-old`, `${kind}-bad`, `${kind}-lost`];
  const entities = (kind: string) =>
    ['new', 'old', 'lost'].map((n) => ({ id: `${kind}-id-${n}`, name: `${kind}-${n}` }));
  const ada = [{ uid: 'u1', firstname: 'Ada', lastname: 'Lovelace' }];
  stubServer({
    legacy: [...names('c'), ...names('t')],
    circles: entities('c'),
    tags: entities('t'),
    contacts: { 'c-old': ada, 't-old': ada },
    intercept: (method, url, body) => {
      const name = (body as { name?: string } | undefined)?.name ?? '';
      const lookup = url.searchParams.get('circle_legacy') ?? '';
      const isMembership = /\/(members|contacts)$/.test(url.pathname) && method === 'POST';
      if (name.endsWith('-bad') || lookup.endsWith('-lost') || isMembership) {
        throw new TypeError('Failed to fetch');
      }
      return name.endsWith('-old') || name.endsWith('-lost') ? 409 : undefined;
    },
  });

  await goToApply('c-new', names('t'), lng);

  const error = tr('common.networkError', {}, lng);
  const contact = 'Ada Lovelace';
  fireEvent.click(screen.getByRole('button', { name: tr('triage.createEntities', {}, lng) }));
  await waitFor(() => expect(resultRows()).toHaveLength(8));
  const created: ExpectedRow[] = [
    ['triage.circleCreated', { name: 'c-new' }],
    ['triage.circleAlreadyExists', { name: 'c-old' }],
    ['triage.circleCreateFailed', { name: 'c-bad', error }],
    ['triage.circleAlreadyExists', { name: 'c-lost' }],
    ['triage.tagCreated', { name: 't-new' }],
    ['triage.tagAlreadyExists', { name: 't-old' }],
    ['triage.tagCreateFailed', { name: 't-bad', error }],
    ['triage.tagAlreadyExists', { name: 't-lost' }],
  ];
  // Biggest legacy groups sort first, so "old" (one contact) leads each kind.
  const bySize = [1, 0, 2, 3, 5, 4, 6, 7].map((i) => created[i]);
  expectTranslated(resultRows(), bySize, lng);

  fireEvent.click(screen.getByRole('button', { name: tr('triage.addMembers', {}, lng) }));
  await waitFor(() => expect(resultRows()).toHaveLength(18));
  const failedSummary = (key: string, name: string): ExpectedRow => [
    'triage.memberSummaryWithDetails',
    {
      summary: tr(key, { count: 0, name }, lng),
      details: tr('triage.failedContacts', { count: 1 }, lng),
    },
  ];
  const added: ExpectedRow[] = [
    ['triage.circleAddFailed', { contact, name: 'c-old', error }],
    failedSummary('triage.circleSummary', 'c-old'),
    ['triage.circleSummary', { count: 0, name: 'c-new' }],
    ['triage.circleNotFound', { name: 'c-bad' }],
    ['triage.circleContactsFailed', { name: 'c-lost', error }],
    ['triage.tagAddFailed', { contact, name: 't-old', error }],
    failedSummary('triage.tagSummary', 't-old'),
    ['triage.tagSummary', { count: 0, name: 't-new' }],
    ['triage.tagNotFound', { name: 't-bad' }],
    ['triage.tagContactsFailed', { name: 't-lost', error }],
  ];
  expectTranslated(resultRows().slice(8), added, lng);
});

test('a failure to list circles and tags is translated', async () => {
  await i18n.changeLanguage('de');
  stubServer({
    legacy: ['Family'],
    intercept: (method, url) => {
      if (method === 'GET' && url.pathname.endsWith('/api/v1/circles')) {
        throw new TypeError('Failed to fetch');
      }
      return undefined;
    },
  });

  await goToApply('Family', [], 'de');
  fireEvent.click(screen.getByRole('button', { name: tr('triage.addMembers', {}, 'de') }));

  await waitFor(() => expect(resultRows()).toHaveLength(1));
  const options = { error: tr('common.networkError', {}, 'de') };
  expect(resultRows()).toEqual([tr('triage.fetchEntitiesFailed', options, 'de')]);
  expect(resultRows()).not.toEqual([tr('triage.fetchEntitiesFailed', options, 'en')]);
});
