import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import PrepViewPage from './PrepViewPage';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function mockBriefingFetch(
  data: unknown,
  preferences: unknown[] = [],
  gifts: unknown[] = [],
  failAuxiliary = false,
) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url.includes('/briefing')) {
        return { ok: true, json: async () => data };
      }
      if (url.includes('/preferences') || url.includes('/gifts')) {
        if (failAuxiliary) {
          return { ok: false, status: 500, json: async () => ({ message: 'boom' }) };
        }
      }
      if (url.includes('/preferences')) {
        return { ok: true, json: async () => ({ preferences, total: preferences.length }) };
      }
      if (url.includes('/gifts')) {
        return { ok: true, json: async () => ({ gifts, next_cursor: '', limit: 100 }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/contacts/1/prep']}>
      <SnackbarProvider>
        <DateFormatProvider>
          <Routes>
            <Route path="/contacts/:id/prep" element={<PrepViewPage />} />
          </Routes>
        </DateFormatProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

const fullBriefing = {
  contact_id: 1,
  uid: 'alice-uid',
  name: 'Alice Wonder',
  kind: 'human',
  photo_thumbnail: '',
  last_activity: {
    id: 9,
    title: 'Coffee',
    type: 'visit',
    description: 'Talked about her garden plans',
    date: '2026-08-02T10:00:00Z',
  },
  recent_notes: [{ ID: 3, content: 'Talks about her garden', date: '2026-07-30T00:00:00Z' }],
  open_agenda_items: [{ id: 'a1', entity_id: 'alice-uid', content: 'Ask about the surgery' }],
  relationships: [
    {
      edge: { id: 'e1', source_id: 'bob-uid', target_id: 'alice-uid', type: 'spouse_of' },
      other_party_contact_id: 2,
      other_party_name: 'Bob Marley',
      display_token: 'spouse_of',
    },
  ],
  life_events: [{ id: 'le1', entity_id: 'alice-uid', type: 'graduated', description: 'PhD' }],
  upcoming_reminders: [{ ID: 5, message: 'Send card', remind_at: '2026-08-10T09:00:00Z' }],
  upcoming_dates: [{ label: 'birthday', date: '--01-15', days_until: 10 }],
  cadence: {
    policy: { id: 'p1', entity_id: 'alice-uid', target_interval_days: 30 },
    health: {
      has_qualifying_interaction: true,
      last_interaction: '2026-08-02T10:00:00Z',
      next_due: '2026-09-01T00:00:00Z',
      overdue_by: 3,
    },
  },
};

test('shows a subtitle explaining what the briefing contains', async () => {
  mockBriefingFetch(fullBriefing);
  renderPage();

  expect(
    await screen.findByText(
      'A quick briefing before you see or call: recent history, open agenda, and upcoming dates.',
    ),
  ).toBeInTheDocument();
});

test('renders every briefing block from the composition endpoint', async () => {
  mockBriefingFetch(fullBriefing);
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  expect(screen.getByText('Relationship health')).toBeInTheDocument();
  expect(screen.getByText('3 days overdue')).toBeInTheDocument();

  expect(screen.getByText('Things to bring up')).toBeInTheDocument();
  expect(screen.getByText(/Ask about the surgery/)).toBeInTheDocument();

  expect(screen.getByText('Last interaction')).toBeInTheDocument();
  expect(screen.getByText(/Coffee/)).toBeInTheDocument();
  expect(screen.getByText(/Talked about her garden plans/)).toBeInTheDocument();

  expect(screen.getByText('Recent notes')).toBeInTheDocument();
  expect(screen.getByText(/Talks about her garden/)).toBeInTheDocument();

  expect(screen.getByText('People around them')).toBeInTheDocument();
  expect(screen.getByText(/Bob Marley/)).toBeInTheDocument();

  expect(screen.getByText('Life events')).toBeInTheDocument();
  expect(screen.getByText(/Graduated/)).toBeInTheDocument();

  expect(screen.getByText('Upcoming reminders')).toBeInTheDocument();
  expect(screen.getByText(/Send card/)).toBeInTheDocument();

  expect(screen.getByText('Upcoming dates')).toBeInTheDocument();
});

// #2915: a reminder materialized from an occasion is machine-synthesized and
// its stored message carries the server's English "Occasion — " prefix. Every
// reminder view must render it through reminderTitle() so the localized title
// replaces that prefix; the prep view printed the stored message as-is, which
// is what the pseudo-locale pass caught on /contacts/:id/prep.
test('renders an occasion reminder through the localized title (#2915)', async () => {
  mockBriefingFetch({
    ...fullBriefing,
    upcoming_reminders: [
      {
        ID: 6,
        // New rows store "label: name" with no prefix; the view adds the
        // localized occasion title.
        message: 'Birthday: Alice Wonder',
        remind_at: '2026-08-10T09:00:00Z',
        occasion_obligation_id: 'ob-1',
      },
    ],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  expect(screen.getByText(/Occasion — Birthday: Alice Wonder/)).toBeInTheDocument();
});

// #2920 item 4: only contact-provided text may be exempt from the pseudo-locale
// scan, so the marked nodes must exist for real names/activities and must not
// mark the translated fallback.
test('marks contact-provided briefing text as user content', async () => {
  mockBriefingFetch(fullBriefing);
  renderPage();

  const heading = await screen.findByRole('heading', { level: 1 });
  expect(heading).toHaveTextContent('Alice Wonder');
  expect(heading).toHaveAttribute('data-user-content');

  expect(screen.getByText('Coffee (visit)')).toHaveAttribute('data-user-content');
  expect(screen.getByText('Talked about her garden plans')).toHaveAttribute('data-user-content');
});

test('does not mark the translated fallback name or an absent description', async () => {
  mockBriefingFetch({
    ...fullBriefing,
    name: '',
    last_activity: { ...fullBriefing.last_activity, type: '', description: '' },
  });
  renderPage();

  const heading = await screen.findByRole('heading', { level: 1 });
  expect(heading).toHaveTextContent('Unknown');
  expect(heading).not.toHaveAttribute('data-user-content');

  // The activity title is still user-entered; the empty description renders
  // no marked node.
  expect(screen.getByText('Coffee')).toHaveAttribute('data-user-content');
  expect(screen.queryByText('Talked about her garden plans')).toBeNull();
});

test('renders preferences and unbought gift ideas from their own endpoints', async () => {
  mockBriefingFetch(
    fullBriefing,
    [
      {
        id: 'p1',
        entity_id: 'alice-uid',
        category: 'food',
        value: 'Ramen',
        sensitivity: 'normal',
      },
    ],
    [
      {
        id: 'g1',
        entity_id: 'alice-uid',
        status: 'idea',
        description: 'Pottery wheel',
        occasion: 'birthday',
      },
      {
        id: 'g2',
        entity_id: 'alice-uid',
        status: 'given',
        description: 'Mug',
      },
    ],
  );
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  await waitFor(() => expect(screen.getByText('Preferences')).toBeInTheDocument());

  expect(screen.getByText(/Food: Ramen/)).toBeInTheDocument();
  expect(screen.getByText('Ideas')).toBeInTheDocument();
  expect(screen.getByText(/Pottery wheel \(birthday\)/)).toBeInTheDocument();
  // A given gift is a record, not an idea.
  expect(screen.queryByText(/Mug/)).toBeNull();
});

test('renders preference notes and an occasion-less gift idea', async () => {
  mockBriefingFetch(
    fullBriefing,
    [
      {
        id: 'p1',
        entity_id: 'alice-uid',
        category: 'food',
        value: 'Ramen',
        notes: 'No pork',
        sensitivity: 'normal',
      },
    ],
    [
      {
        id: 'g1',
        entity_id: 'alice-uid',
        status: 'idea',
        description: 'Pottery wheel',
      },
    ],
  );
  renderPage();

  await waitFor(() => expect(screen.getByText('Preferences')).toBeInTheDocument());

  expect(screen.getByText(/Ramen \(No pork\)/)).toBeInTheDocument();
  expect(screen.getByText(/Pottery wheel/)).toBeInTheDocument();
  expect(screen.queryByText(/\(birthday\)/)).toBeNull();
});

test('auxiliary preferences/gift failures leave the briefing visible', async () => {
  mockBriefingFetch(fullBriefing, [], [], true);
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  expect(screen.getByText('Things to bring up')).toBeInTheDocument();
  expect(screen.queryByText('Preferences')).toBeNull();
  expect(screen.queryByText('Ideas')).toBeNull();
});

test('a briefing without a uid does not fetch preferences or gifts', async () => {
  mockBriefingFetch({ ...fullBriefing, uid: '' });
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());

  const fetchMock = vi.mocked(fetch);
  const urls = fetchMock.mock.calls.map(([url]) => String(url));
  expect(urls.some((url) => url.includes('/preferences'))).toBe(false);
  expect(urls.some((url) => url.includes('/gifts'))).toBe(false);
});

test('degrades gracefully when every block is empty', async () => {
  mockBriefingFetch({
    contact_id: 1,
    uid: 'empty-uid',
    name: 'Empty',
    kind: '',
    photo_thumbnail: '',
    recent_notes: [],
    open_agenda_items: [],
    relationships: [],
    life_events: [],
    upcoming_reminders: [],
    upcoming_dates: [],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Empty')).toBeInTheDocument());

  // Header renders, but no cadence card, no agenda, no interaction blocks.
  expect(screen.getByText('No interactions recorded yet')).toBeInTheDocument();
  expect(screen.queryByText('Things to bring up')).toBeNull();
  expect(screen.queryByText('Relationship health')).toBeNull();
  expect(screen.queryByText('People around them')).toBeNull();
});

// The test above passes `[]` for every block — a shape the server does NOT
// send. The blocks were tagged `omitempty` in Go, so a contact with no history
// came back as `{contact_id, uid, name, kind}` with all six blocks *absent*,
// and `briefing.open_agenda_items.length` threw, taking the whole page into the
// ErrorBoundary. Every freshly-created contact was in that state, so the prep
// view was broken on first use while both this suite and the Go suite stayed
// green.
//
// The server now always emits `[]` and getContactBriefing normalises anyway.
// This test pins the response shape that actually shipped, so a regression on
// either side is caught here rather than by a user.
test('survives a response that omits every collection block entirely', async () => {
  mockBriefingFetch({
    contact_id: 1,
    uid: 'bare-uid',
    name: 'Bare Minimum',
    kind: 'human',
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Bare Minimum')).toBeInTheDocument());

  // Rendered the page rather than the ErrorBoundary's failure surface.
  expect(screen.getByText('No interactions recorded yet')).toBeInTheDocument();
  expect(screen.queryByText('Things to bring up')).toBeNull();
  expect(screen.queryByText('Upcoming dates')).toBeNull();
});

test('cadence card shows on-track when overdue_by is zero', async () => {
  mockBriefingFetch({
    ...fullBriefing,
    cadence: {
      policy: { id: 'p1', entity_id: 'alice-uid', target_interval_days: 30 },
      health: {
        has_qualifying_interaction: true,
        last_interaction: '2026-08-01T10:00:00Z',
        next_due: '2026-08-31T00:00:00Z',
        overdue_by: 0,
      },
    },
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  expect(screen.getByText('Relationship health')).toBeInTheDocument();
  expect(screen.getByText('On track')).toBeInTheDocument();
  expect(screen.queryByText(/days overdue/)).toBeNull();
});

test.each([
  ['household', 'Ambient contact (lives with you)'],
  ['flag', 'Ambient contact (marked)'],
] as const)(
  'cadence card explains an ambient contact (%s), never overdue',
  async (reason, text) => {
    mockBriefingFetch({
      ...fullBriefing,
      cadence: {
        policy: { id: 'p1', entity_id: 'alice-uid', target_interval_days: 30 },
        health: {
          has_qualifying_interaction: false,
          overdue_by: 0,
          ambient: true,
          ambient_reason: reason,
        },
      },
    });
    renderPage();

    await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
    expect(screen.getByText(text)).toBeInTheDocument();
    expect(screen.queryByText(/days overdue/)).toBeNull();
    expect(screen.queryByText('On track')).toBeNull();
  },
);

test('cadence card shows no-interactions state without a qualifying interaction ever', async () => {
  mockBriefingFetch({
    ...fullBriefing,
    cadence: {
      policy: { id: 'p1', entity_id: 'alice-uid', target_interval_days: 30 },
      health: { has_qualifying_interaction: false, overdue_by: 0 },
    },
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  expect(screen.getByText('Relationship health')).toBeInTheDocument();
  expect(screen.getByText(/No qualifying interactions yet/)).toBeInTheDocument();
});

test('relationship row renders a link chip pointing at the other contact', async () => {
  mockBriefingFetch({
    ...fullBriefing,
    relationships: [
      {
        edge: { id: 'e1', source_id: 'bob-uid', target_id: 'alice-uid', type: 'friend_of' },
        other_party_contact_id: 42,
        other_party_name: 'Bob Marley',
        display_token: 'friend_of',
      },
    ],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Alice Wonder')).toBeInTheDocument());
  expect(screen.getByText(/Bob Marley/)).toBeInTheDocument();

  // The "View" chip is an <a> wrapping the chip; assert the link resolves
  // to the other party's numeric contact route.
  const viewChip = screen.getByText('View');
  expect(viewChip.closest('a')).toHaveAttribute('href', '/contacts/42');
});

test('shows an error state when the fetch fails', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => ({
      ok: false,
      status: 500,
      statusText: 'Internal Server Error',
      json: async () => ({ error: 'boom' }),
    })),
  );
  renderPage();

  // The error path surfaces via the Snackbar + the inline error alert; assert
  // on the inline alert (any text) rather than a specific message, since
  // handleFetchError/ApiError formatting is a shared utility with its own tests.
  await waitFor(() => {
    const alert = document.querySelector('.MuiAlert-message');
    expect(alert).not.toBeNull();
  });
});

// Issue #4491: the server caps a page at 100 rows, so both lists have to follow
// next_cursor. Row 101 is on page two.
function mockPagedAuxiliaryFetch(failSecondPageOf?: 'preferences' | 'gifts') {
  const rows = {
    preferences: Array.from({ length: 101 }, (_, i) => ({
      id: `p${i + 1}`,
      entity_id: 'alice-uid',
      category: 'food',
      value: `Dish number ${i + 1}`,
      sensitivity: 'normal',
    })),
    gifts: Array.from({ length: 101 }, (_, i) => ({
      id: `g${i + 1}`,
      entity_id: 'alice-uid',
      description: `Gift number ${i + 1}`,
      status: 'idea',
    })),
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
      if (url.pathname.endsWith('/briefing')) {
        return { ok: true, json: async () => fullBriefing };
      }
      const key = url.pathname.endsWith('/gifts') ? 'gifts' : 'preferences';
      const secondPage = url.searchParams.get('cursor') === `${key}-page-2`;
      if (secondPage && key === failSecondPageOf) {
        return { ok: false, status: 500, json: async () => ({ error: 'boom' }) };
      }
      return {
        ok: true,
        json: async () => ({
          [key]: secondPage ? rows[key].slice(100) : rows[key].slice(0, 100),
          total: 101,
          next_cursor: secondPage ? '' : `${key}-page-2`,
          limit: 100,
        }),
      };
    }),
  );
}

test('shows preferences and gift ideas from the second page (#4491)', async () => {
  mockPagedAuxiliaryFetch();
  renderPage();

  expect(await screen.findByText(/Dish number 1$/)).toBeInTheDocument();
  expect(screen.getByText(/Gift number 1$/)).toBeInTheDocument();
  expect(screen.getByText(/Dish number 101$/)).toBeInTheDocument();
  expect(screen.getByText(/Gift number 101$/)).toBeInTheDocument();
});

test.each([
  ['preferences', /Dish number/, /Gift number 101$/],
  ['gifts', /Gift number/, /Dish number 101$/],
] as const)(
  'hides only the %s section when its second page fails (#4491)',
  async (failing, hidden, shown) => {
    mockPagedAuxiliaryFetch(failing);
    renderPage();

    expect(await screen.findByText(shown)).toBeInTheDocument();
    expect(screen.queryByText(hidden)).toBeNull();
  },
);

test('ignores preferences that arrive after moving to another contact (#4491)', async () => {
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
      if (url.pathname.endsWith('/briefing')) {
        const id = url.pathname.split('/').at(-2);
        return { ok: true, json: async () => ({ ...fullBriefing, uid: `uid-${id}` }) };
      }
      const uid = url.searchParams.get('entity_id') ?? '';
      if (uid === 'uid-1') await held;
      return {
        ok: true,
        json: async () => ({
          preferences: [
            {
              id: uid,
              entity_id: uid,
              category: 'food',
              value: `Dish of ${uid}`,
              sensitivity: 'normal',
            },
          ],
          gifts: [],
          next_cursor: '',
        }),
      };
    }),
  );
  render(
    <MemoryRouter initialEntries={['/contacts/1/prep']}>
      <SnackbarProvider>
        <DateFormatProvider>
          <Link to="/contacts/2/prep">next contact</Link>
          <Routes>
            <Route path="/contacts/:id/prep" element={<PrepViewPage />} />
          </Routes>
        </DateFormatProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(3));

  fireEvent.click(screen.getByText('next contact'));
  expect(await screen.findByText(/Dish of uid-2$/)).toBeInTheDocument();
  await act(async () => {
    release();
    await held;
    // Let the late answer run through the page.
    await new Promise((resolve) => setTimeout(resolve, 0));
  });

  expect(screen.getByText(/Dish of uid-2$/)).toBeInTheDocument();
  expect(screen.queryByText(/Dish of uid-1$/)).toBeNull();
});
