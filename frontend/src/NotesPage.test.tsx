import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { type ReactNode, useState } from 'react';
import { MemoryRouter, useNavigate } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import NotesPage from './NotesPage';
import { openDatePicker, pickDate } from './testSupport/dateField';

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
});

function mockFetchByUrl(handlers: Record<string, () => unknown>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      for (const [pattern, respond] of Object.entries(handlers)) {
        if (url.includes(pattern)) {
          return { ok: true, json: async () => respond() };
        }
      }
      if (url.includes('/images'))
        return { ok: true, json: async () => ({ images: [], total: 0 }) };
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

// #3164: the no-filter empty state explains the page and repeats its create action.
const NO_NOTES =
  'No notes yet. Notes keep what you want to remember about people — write one now and file it under a contact whenever you like.';

const emptyNotesResponse = () => ({
  notes: [],
  next_cursor: '',
  limit: 25,
});

const twoUnfiledNotesResponse = () => ({
  notes: [
    {
      ID: 1,
      content: 'First note',
      date: '2026-01-01T00:00:00Z',
      contact_id: null,
      CreatedAt: '2026-01-01T00:00:00Z',
      UpdatedAt: '2026-01-01T00:00:00Z',
    },
    {
      ID: 2,
      content: 'Second note',
      date: '2026-01-02T00:00:00Z',
      contact_id: null,
      CreatedAt: '2026-01-02T00:00:00Z',
      UpdatedAt: '2026-01-02T00:00:00Z',
    },
  ],
  next_cursor: '',
  limit: 25,
});

function renderPage(url = '/', extra?: ReactNode) {
  return render(
    <MemoryRouter initialEntries={[url]}>
      <SnackbarProvider>
        <AnnouncerProvider>
          <DateFormatProvider>
            <NotesPage />
            {extra}
          </DateFormatProvider>
        </AnnouncerProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

function NavControls() {
  const navigate = useNavigate();
  return (
    <>
      <button type="button" onClick={() => void navigate('/notes')}>
        Navigate to notes
      </button>
      <button type="button" onClick={() => void navigate('/notes?search=tea')}>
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

test('renders empty inbox when no notes exist', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('Notes')).toBeDefined();
  });

  expect(screen.getByText('0')).toBeDefined();
  expect(screen.getByText(NO_NOTES)).toBeDefined();
});

// #2744: every note shows its own date, so the list is ordered by that date
// (GET /notes?sort=date), not by last edit; "Load more" keeps the same sort.
test('requests notes ordered by their date, on the first page and on Load more (#2744)', async () => {
  const urls: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      urls.push(url);
      if (url.includes('/notes?')) {
        const more = url.includes('cursor=');
        return {
          ok: true,
          json: async () => ({
            notes: [
              {
                ID: more ? 2 : 1,
                content: more ? 'Older note' : 'Newest note',
                date: '2026-01-01T00:00:00Z',
                contact_id: null,
                CreatedAt: '2026-01-01T00:00:00Z',
                UpdatedAt: '2026-01-01T00:00:00Z',
              },
            ],
            next_cursor: more ? '' : 'date:abc',
            limit: 25,
          }),
        };
      }
      return { ok: true, json: async () => ({ images: [], total: 0 }) };
    }),
  );
  renderPage();
  expect(await screen.findByText('Newest note')).toBeDefined();
  fireEvent.click(await screen.findByRole('button', { name: 'Load more' }));
  expect(await screen.findByText('Older note')).toBeDefined();
  const noteCalls = urls.filter((u) => u.includes('/notes?'));
  expect(noteCalls).toHaveLength(2);
  for (const u of noteCalls) expect(new URL(u, 'http://x').searchParams.get('sort')).toBe('date');
  expect(new URL(noteCalls[1], 'http://x').searchParams.get('cursor')).toBe('date:abc');
});

test('renders notes list and shows unfiled count', async () => {
  mockFetchByUrl({ '/notes?': twoUnfiledNotesResponse });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('First note')).toBeDefined();
  });

  expect(screen.getByText('Second note')).toBeDefined();
  expect(screen.getByText('2')).toBeDefined();

  // #196 (audit gap, N-1's sibling): a note's edit/delete actions were
  // revealed only on `&:hover .edit-actions` -- no `:focus-within` -- so
  // keyboard focus landed on a fully transparent control.
  const css = Array.from(document.querySelectorAll('style'))
    .map((s) => s.textContent || '')
    .join('\n');
  expect(css).toContain(':focus-within .edit-actions');
});

// T1: When every note has a contact_id, the inbox is empty. The backend
// filters notes by contact_id IS NULL, so all-filed = empty inbox.
// This proves the data pipeline: the frontend faithfully shows whatever
// the server returns, and the count reflects it.
test('inbox is empty when all notes are filed', async () => {
  const allFiledResponse = () => ({
    notes: [],
    next_cursor: '',
    limit: 25,
  });
  mockFetchByUrl({ '/notes?': allFiledResponse });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('Notes')).toBeDefined();
  });

  expect(screen.getByText('0')).toBeDefined();
  expect(screen.getByText(NO_NOTES)).toBeDefined();
});

// T17: with a non-empty next_cursor the Load more button appears and appends
// the next cursor page; once next_cursor is empty it disappears.
test('renders Load more and appends the next cursor page', async () => {
  const pageOne = () => ({
    notes: [
      {
        ID: 1,
        content: 'First note',
        date: '2026-01-01T00:00:00Z',
        contact_id: null,
        CreatedAt: '2026-01-01T00:00:00Z',
        UpdatedAt: '2026-01-01T00:00:00Z',
      },
    ],
    next_cursor: 'CURSOR-1',
    limit: 25,
  });
  const pageTwo = () => ({
    notes: [
      {
        ID: 2,
        content: 'Second note',
        date: '2026-01-02T00:00:00Z',
        contact_id: null,
        CreatedAt: '2026-01-02T00:00:00Z',
        UpdatedAt: '2026-01-02T00:00:00Z',
      },
    ],
    next_cursor: '',
    limit: 25,
  });
  // First request (no cursor) → pageOne; second request (?cursor=CURSOR-1) → pageTwo.
  mockFetchByUrl({
    'cursor=CURSOR-1': pageTwo,
    '/notes?': pageOne,
  });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('First note')).toBeDefined();
  });

  const loadMore = screen.getByText('Load more');
  expect(loadMore).toBeDefined();

  loadMore.click();

  await waitFor(() => {
    expect(screen.getByText('Second note')).toBeDefined();
  });
  // Both pages' notes are now shown and the button is gone (next_cursor empty).
  expect(screen.queryByText('Load more')).toBeNull();
  expect(screen.getByText('First note')).toBeDefined();
  expect(screen.getByText('2')).toBeDefined();
});

// T8: The Add Note button is present and clickable.
test('renders the Add Note button', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('Notes')).toBeDefined();
  });

  expect(screen.getAllByText('Add Note')[0]).toBeDefined();
});

// T9: The filter/search bar is rendered.
test('renders the filter and search bar', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => {
    expect(screen.getByText('Notes')).toBeDefined();
  });

  // Filter inputs exist
  expect(screen.getByLabelText('Search...')).toBeDefined();
  expect(screen.getByLabelText('From')).toBeDefined();
  expect(screen.getByLabelText('To')).toBeDefined();
});

// N4's ticket asks for a test proving that "a note that gains a contact
// disappears from the inbox". The suite covered the adjacent case (a response
// with no notes renders as empty) but never the assign action itself, so the
// filing path -- the whole point of the inbox -- was untested.
test('assigning a contact files the note and removes it from the inbox', async () => {
  // The server returns the note as unfiled first; once it has been PUT with a
  // contact_id it no longer matches `contact_id IS NULL`, so the refetch that
  // follows a save returns an empty inbox. Flipping this flag is what models
  // that server-side behaviour.
  let filed = false;
  const putBodies: string[] = [];

  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string; body?: string }) => {
      if (options?.method === 'PUT') {
        putBodies.push(options.body ?? '');
        filed = true;
        return { ok: true, json: async () => ({ message: 'ok' }) };
      }
      // The dialog's debounced contact search.
      if (url.includes('/contacts?')) {
        return {
          ok: true,
          json: async () => ({
            contacts: [{ id: 7, uid: 'uid-7', firstname: 'Charlie', lastname: 'Chaplin' }],
          }),
        };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () =>
            filed
              ? { notes: [], next_cursor: '', limit: 25, total: 0 }
              : {
                  notes: [
                    {
                      ID: 1,
                      content: 'File me onto someone',
                      date: '2026-01-01T00:00:00Z',
                      contact_id: null,
                      CreatedAt: '2026-01-01T00:00:00Z',
                      UpdatedAt: '2026-01-01T00:00:00Z',
                    },
                  ],
                  next_cursor: '',
                  limit: 25,
                  total: 1,
                },
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  renderPage();

  await waitFor(() => expect(screen.getByText('File me onto someone')).toBeDefined());
  // The inbox view is the Unfiled filter (the page lists every note by default, #2180).
  fireEvent.click(screen.getByRole('button', { name: 'Unfiled' }));
  await waitFor(() => expect(screen.getByText('File me onto someone')).toBeDefined());
  expect(screen.getByText('1')).toBeDefined();

  // Open the note for editing (the row's icon button).
  const editButtons = screen.getAllByRole('button');
  fireEvent.click(editButtons[editButtons.length - 1]);

  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());

  // Assign a contact through the debounced Autocomplete.
  const picker = screen.getByPlaceholderText('Search contacts...');
  fireEvent.change(picker, { target: { value: 'Charlie' } });
  await waitFor(() => expect(screen.getByText('Charlie Chaplin')).toBeDefined(), { timeout: 3000 });
  fireEvent.click(screen.getByText('Charlie Chaplin'));

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  // The save must actually carry the contact id -- filing is the point.
  await waitFor(() => expect(putBodies.length).toBe(1));
  expect(JSON.parse(putBodies[0]).contact_id).toBe(7);

  // ...and the note must leave the inbox, with the queue depth following it.
  await waitFor(() => expect(screen.queryByText('File me onto someone')).toBeNull());
  expect(screen.getByText('No unfiled notes')).toBeDefined();
  expect(screen.getByText('0')).toBeDefined();
});

// The empty-inbox copy differs from the empty-*filter* copy: once a search
// or date filter is active, "No notes yet" would be misleading -- there
// may be plenty of notes, just none matching. This branch was rendered but
// never asserted.
test('shows the filtered-empty message once a search excludes every note', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  fireEvent.change(screen.getByLabelText('Search...'), { target: { value: 'zzz-no-such-note' } });

  await waitFor(() => expect(screen.getByText('No notes match your filters')).toBeDefined());
  expect(screen.queryByText(NO_NOTES)).toBeNull();
});

// Error state: a rejected POST must keep the compose dialog open and show an
// inline error instead of closing as if the note had been saved.
test('a failed note creation shows an inline error and keeps the dialog open', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string }) => {
      if (options?.method === 'POST') {
        return {
          ok: false,
          status: 500,
          json: async () => ({ error: { message: 'could not save' } }),
        };
      }
      if (url.includes('/contacts')) {
        return { ok: true, json: async () => ({ contacts: [] }) };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () => ({ notes: [], next_cursor: '', limit: 25, total: 0 }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  fireEvent.click(screen.getAllByText('Add Note')[0]);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());

  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'draft note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(screen.getByText('Failed to save note')).toBeDefined());
  // The dialog is still mounted so the user's draft is not lost.
  expect(screen.getByRole('dialog')).toBeDefined();
});

// The chip is a queue depth, so it must render the server's `total` rather
// than the number of rows on the loaded page. Rendering notes.length
// under-counted anyone with more than one page of unfiled notes, and the
// number then grew as they clicked "Load more".
test('unfiled count shows the server total, not the loaded page length', async () => {
  mockFetchByUrl({
    '/notes?': () => ({
      notes: [
        {
          ID: 1,
          content: 'First note',
          date: '2026-01-01T00:00:00Z',
          contact_id: null,
          CreatedAt: '2026-01-01T00:00:00Z',
          UpdatedAt: '2026-01-01T00:00:00Z',
        },
        {
          ID: 2,
          content: 'Second note',
          date: '2026-01-02T00:00:00Z',
          contact_id: null,
          CreatedAt: '2026-01-02T00:00:00Z',
          UpdatedAt: '2026-01-02T00:00:00Z',
        },
      ],
      next_cursor: 'more-pages-exist',
      limit: 2,
      total: 42,
    }),
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('First note')).toBeDefined());

  expect(screen.getByText('42')).toBeDefined();
  expect(screen.queryByText('2'), 'must not render the page length as the queue depth').toBeNull();
});

// The info affordance explains the otherwise-unlabelled inbox. Its popover
// only mounts on click; assert the explanation actually reaches the user.
test('the info button opens the explanation popover', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^About / }));

  expect(await screen.findByText(/All your notes are listed here/i)).toBeDefined();
});

// The From/To date filters wire a picked day into notesParams; the field shows
// the date-format preference and stays controlled.
test('the from/to date filters accept input', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();

  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  await pickDate('From', '2026-01-01');
  await pickDate('To', '2026-02-01');

  // The field shows the picked day in the preferred format (EU by default),
  // not the browser-native mm/dd/yyyy.
  expect(screen.getByRole('textbox', { name: 'From' })).toHaveValue('01.01.2026');
  expect(screen.getByRole('textbox', { name: 'To' })).toHaveValue('01.02.2026');
});

// --- ADR 0008: If-Match + 412 conflict dialog ---------------------------------

function stubStaleNotes(status: number) {
  const calls: { method: string; headers?: Record<string, string> }[] = [];
  let listGets = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: RequestInit) => {
      const method = (options?.method || 'GET').toUpperCase();
      calls.push({ method, headers: options?.headers as Record<string, string> });
      if (method === 'PUT' || method === 'DELETE') {
        return {
          ok: false,
          status,
          statusText: 'Precondition Failed',
          json: async () => ({
            error: {
              code: status === 412 ? 'PRECONDITION_FAILED' : 'INTERNAL',
              message: 'stale',
              details: {},
            },
          }),
        };
      }
      if (url.includes('/notes')) {
        listGets += 1;
        return {
          ok: true,
          json: async () => ({
            notes: [
              {
                ID: 1,
                revision: 9,
                content: 'Stale me',
                date: '2026-01-01T00:00:00Z',
                contact_id: null,
                CreatedAt: '2026-01-01T00:00:00Z',
                UpdatedAt: '2026-01-01T00:00:00Z',
              },
            ],
            next_cursor: '',
            limit: 25,
            total: 1,
          }),
        };
      }
      return { ok: true, json: async () => ({ contacts: [] }) };
    }),
  );
  return { calls, listGets: () => listGets };
}

async function openStaleNote() {
  renderPage();
  await waitFor(() => expect(screen.getByText('Stale me')).toBeDefined());
  const buttons = screen.getAllByRole('button');
  fireEvent.click(buttons[buttons.length - 1]);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
}

test('a note save sends its revision as If-Match; a 412 opens the conflict dialog', async () => {
  const { calls, listGets } = stubStaleNotes(412);
  await openStaleNote();
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Changed elsewhere')).toBeDefined();
  expect(calls.find((c) => c.method === 'PUT')?.headers?.['If-Match']).toBe('"9"');

  // Keep editing leaves the edit dialog open.
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() => expect(screen.queryByText('Changed elsewhere')).toBeNull());
  expect(screen.getByRole('button', { name: 'Save' })).toBeDefined();

  // Load latest closes the edit and refetches the list.
  const before = listGets();
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Load latest version' }));
  await waitFor(() => expect(listGets()).toBeGreaterThan(before));
  await waitFor(() => expect(screen.queryByRole('button', { name: 'Save' })).toBeNull());
});

test('a 412 on note delete opens the conflict dialog', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const { calls } = stubStaleNotes(412);
  await openStaleNote();
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(await screen.findByText('Changed elsewhere')).toBeDefined();
  expect(calls.find((c) => c.method === 'DELETE')?.headers?.['If-Match']).toBe('"9"');
});

test('a non-412 failure on note save shows no conflict dialog and keeps the edit open', async () => {
  const { calls } = stubStaleNotes(500);
  await openStaleNote();

  // A cleared date takes the "now" fallback on save.
  openDatePicker('Date');
  fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true));
  expect(screen.queryByText('Changed elsewhere')).toBeNull();
  expect(screen.getByRole('button', { name: 'Save' })).toBeDefined();
});

test('a non-412 failure on note delete shows no conflict dialog and keeps the edit open', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const { calls } = stubStaleNotes(500);
  await openStaleNote();
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() => expect(calls.some((c) => c.method === 'DELETE')).toBe(true));
  expect(screen.queryByText('Changed elsewhere')).toBeNull();
  expect(screen.getByRole('button', { name: 'Save' })).toBeDefined();
});

// Issue #2180: the Notes page lists ALL notes by default, like Activities,
// with the contact shown per note and an all / unfiled filter. The server
// returns unfiled-only unless ?scope=all is sent.
const filedNote = {
  ID: 10,
  content: 'Linked to Ada',
  date: '2026-01-03T00:00:00Z',
  contact_id: 5,
  contact: { ID: 5, firstname: 'Ada', lastname: 'Lovelace' },
  CreatedAt: '2026-01-03T00:00:00Z',
  UpdatedAt: '2026-01-03T00:00:00Z',
};
const unfiledNote = {
  ID: 11,
  content: 'Nobody yet',
  date: '2026-01-04T00:00:00Z',
  contact_id: null,
  contact: { ID: 0 },
  CreatedAt: '2026-01-04T00:00:00Z',
  UpdatedAt: '2026-01-04T00:00:00Z',
};

function mockScopedNotes(urls: string[]) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      // Note image galleries are loaded per note; they are not part of the
      // filter/count assertions in these tests.
      if (url.includes('/images'))
        return { ok: true, json: async () => ({ images: [], total: 0 }) };
      urls.push(url);
      if (!url.includes('/notes')) throw new Error(`unexpected fetch: ${url}`);
      const all = url.includes('scope=all');
      return {
        ok: true,
        json: async () => ({
          notes: all ? [filedNote, unfiledNote] : [unfiledNote],
          next_cursor: '',
          limit: 25,
          total: all ? 2 : 1,
        }),
      };
    }),
  );
}

test('lists filed and unfiled notes by default and shows the contact as a link', async () => {
  const urls: string[] = [];
  mockScopedNotes(urls);
  renderPage();

  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());
  expect(screen.getByText('Nobody yet')).toBeDefined();
  expect(urls[0]).toContain('scope=all');
  expect(urls[0]).toContain('include=contacts');

  const link = screen.getByRole('link', { name: 'Ada Lovelace' });
  expect(link.getAttribute('href')).toBe('/contacts/5');
  // Only the filed note has a contact chip.
  expect(screen.getAllByRole('link')).toHaveLength(1);
  // The header count is the server total for the active filter.
  expect(screen.getByText('2')).toBeDefined();
});

test('the Unfiled filter hides contact-linked notes and the count follows it', async () => {
  const urls: string[] = [];
  mockScopedNotes(urls);
  renderPage();
  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: 'Unfiled' }));

  await waitFor(() => expect(screen.queryByText('Linked to Ada')).toBeNull());
  expect(screen.getByText('Nobody yet')).toBeDefined();
  expect(screen.getByText('1')).toBeDefined();
  expect(urls[urls.length - 1]).not.toContain('scope=all');

  fireEvent.click(screen.getByRole('button', { name: 'All notes' }));
  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());
  expect(screen.getByText('2')).toBeDefined();
});

test('the empty state names the active filter', async () => {
  mockFetchByUrl({
    '/notes?': () => ({ notes: [], next_cursor: '', limit: 25, total: 0 }),
  });
  renderPage();

  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Unfiled' }));
  await waitFor(() => expect(screen.getByText('No unfiled notes')).toBeDefined());
});

test('re-clicking the active filter keeps it selected', async () => {
  const urls: string[] = [];
  mockScopedNotes(urls);
  renderPage();
  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());

  const all = screen.getByRole('button', { name: 'All notes' });
  expect(all.getAttribute('aria-pressed')).toBe('true');
  fireEvent.click(all);
  expect(all.getAttribute('aria-pressed')).toBe('true');
  expect(urls).toHaveLength(1);
});

test('a contact with no last name shows the first name only', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => ({
      ok: true,
      json: async () => ({
        notes: [{ ...filedNote, contact: { ID: 5, firstname: 'Cher' } }],
        next_cursor: '',
        limit: 25,
        total: 1,
      }),
    })),
  );
  renderPage();

  const link = await screen.findByRole('link', { name: 'Cher' });
  expect(link.getAttribute('href')).toBe('/contacts/5');
});

test('editing a contact-linked note keeps its contact and saves the same contact id', async () => {
  const putBodies: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string; body?: string }) => {
      if (options?.method === 'PUT') {
        putBodies.push(options.body ?? '');
        return { ok: true, json: async () => ({ message: 'ok' }) };
      }
      if (url.includes('/contacts?')) {
        return { ok: true, json: async () => ({ contacts: [] }) };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () => ({ notes: [filedNote], next_cursor: '', limit: 25, total: 1 }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Edit note\b/i }));
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(putBodies.length).toBe(1));
  expect(JSON.parse(putBodies[0]).contact_id).toBe(5);
});
test('renders note images and refetches after deleting one', async () => {
  let deletes = 0;
  let listCalls = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string }) => {
      if (url.includes('/images/9') && options?.method === 'DELETE') {
        deletes += 1;
        return { ok: true, json: async () => ({ message: 'Image deleted' }) };
      }
      if (url.includes('/images')) {
        return {
          ok: true,
          json: async () => ({
            images: [
              {
                id: 9,
                note_id: 1,
                thumbnail_url: '/api/v1/notes/1/images/9/thumbnail',
                file_url: '/api/v1/notes/1/images/9/file',
              },
            ],
            total: 1,
          }),
        };
      }
      if (url.includes('/notes?')) {
        listCalls += 1;
        return {
          ok: true,
          json: async () => ({
            notes: [
              {
                ID: 1,
                content: 'with a photo',
                date: '2026-01-01T00:00:00Z',
                contact_id: null,
                CreatedAt: '',
                UpdatedAt: '',
              },
            ],
            next_cursor: '',
            limit: 25,
            total: 1,
          }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText('with a photo')).toBeDefined());
  const del = await screen.findByRole('button', { name: 'Delete photo' });
  fireEvent.click(del);
  await waitFor(() => expect(deletes).toBe(1));
  await waitFor(() => expect(listCalls).toBeGreaterThan(1));
});

// ADR 0040 decision 11 (issue #2004): an image-only note is created empty with
// awaiting_images, and an existing note's text may be cleared (the server
// decides whether a live image keeps it valid).
test('an image-only note is created with awaiting_images and its photo uploads', async () => {
  sessionStorage.clear(); // a draft left by an earlier test would prefill the content
  const posts: { url: string; body: string }[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string; body?: string }) => {
      if (options?.method === 'POST') {
        posts.push({ url, body: options.body ?? '' });
        if (url.includes('/images')) {
          return { ok: true, json: async () => ({ image: { id: 1, note_id: 9 } }) };
        }
        return { ok: true, json: async () => ({ ID: 9, content: '', date: '2026-01-01' }) };
      }
      if (url.includes('/contacts')) {
        return { ok: true, json: async () => ({ contacts: [] }) };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () => ({ notes: [], next_cursor: '', limit: 25, total: 0 }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  fireEvent.click(screen.getAllByText('Add Note')[0]);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  const file = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [file] } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(posts.some((p) => p.url.includes('/notes/9/images'))).toBe(true));
  const create = posts.find((p) => p.url.endsWith('/notes'));
  expect(JSON.parse(create?.body ?? '{}')).toMatchObject({ content: '', awaiting_images: true });
});

// Issue #4111: NotesPage keeps AddNoteDialog mounted with only `open` toggling,
// so a second note in the same page session must create a new note too.
test('saving a second note in the same page session posts it', async () => {
  sessionStorage.clear();
  const createdBodies: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string; body?: string }) => {
      if (options?.method === 'POST' && url.endsWith('/notes')) {
        createdBodies.push(options.body ?? '');
        return {
          ok: true,
          json: async () => ({
            ID: createdBodies.length === 1 ? 9 : 10,
            content: JSON.parse(options.body ?? '{}').content,
            date: '2026-01-01',
          }),
        };
      }
      if (url.includes('/contacts')) {
        return { ok: true, json: async () => ({ contacts: [] }) };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () => ({ notes: [], next_cursor: '', limit: 25, total: 0 }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText(NO_NOTES)).toBeDefined());

  fireEvent.click(screen.getAllByText('Add Note')[0]);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'First note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(createdBodies).toHaveLength(1));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getAllByText('Add Note')[0]);
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  expect(screen.getByLabelText('Content *')).toHaveValue('');
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'Second note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(createdBodies).toHaveLength(2));
  expect(JSON.parse(createdBodies[1]).content).toBe('Second note');
});

test('clearing a note’s text still sends the update; the server decides if it is valid', async () => {
  const putBodies: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string; body?: string }) => {
      if (options?.method === 'PUT') {
        putBodies.push(options.body ?? '');
        return { ok: true, json: async () => ({ message: 'ok' }) };
      }
      if (url.includes('/contacts?')) {
        return { ok: true, json: async () => ({ contacts: [] }) };
      }
      if (url.includes('/notes')) {
        return {
          ok: true,
          json: async () => ({ notes: [filedNote], next_cursor: '', limit: 25, total: 1 }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await waitFor(() => expect(screen.getByText('Linked to Ada')).toBeDefined());

  fireEvent.click(screen.getByRole('button', { name: /^Edit note\b/i }));
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  fireEvent.change(screen.getByRole('textbox', { name: /content/i }), { target: { value: '' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(putBodies.length).toBe(1));
  expect(JSON.parse(putBodies[0]).content).toBe('');
});

// Standing shares (ADR 0042, #2292): a note can be shared from its card; the
// grant names the note's stable uuid, never its integer id.
test('a note offers a standing share that targets its uuid', async () => {
  const posts: Array<{ url: string; body: unknown }> = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (url.includes('/share-grants') && init?.method === 'POST') {
        posts.push({ url, body: JSON.parse(init.body as string) });
        return { ok: true, json: async () => ({ share_grant: { id: 'g1', to_username: 'bob' } }) };
      }
      if (url.includes('/users/directory'))
        return { ok: true, json: async () => ({ users: [{ id: 2, username: 'bob' }] }) };
      if (url.includes('/notes?'))
        return {
          ok: true,
          json: async () => ({
            notes: [
              {
                ID: 1,
                uuid: 'note-uuid-1',
                content: 'First note',
                date: '2026-01-01T00:00:00Z',
                contact_id: null,
              },
            ],
            next_cursor: '',
            limit: 25,
          }),
        };
      if (url.includes('/images'))
        return { ok: true, json: async () => ({ images: [], total: 0 }) };
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  fireEvent.click(await screen.findByRole('button', { name: 'Share note First note' }));
  expect(await screen.findByRole('dialog', { name: 'Share this note' })).toBeInTheDocument();
  const input = await screen.findByRole('combobox', { name: 'Recipient' });
  fireEvent.keyDown(input, { key: 'ArrowDown' });
  fireEvent.click(await screen.findByRole('option', { name: 'bob' }));
  fireEvent.click(screen.getByRole('button', { name: 'Share' }));
  await waitFor(() => expect(posts).toHaveLength(1));
  expect(posts[0].body).toEqual({ to_user_id: 2, entity_type: 'note', entity_id: 'note-uuid-1' });
});

// #2174: the global search links unfiled-note hits here with ?search=<query>.
test('the search query parameter prefills the search box and filters the list', async () => {
  let listUrl = '';
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url.includes('/notes?')) listUrl = url;
      return { ok: true, json: async () => emptyNotesResponse() };
    }),
  );
  renderPage('/notes?search=fair%20idea');

  expect(await screen.findByDisplayValue('fair idea')).toBeDefined();
  await waitFor(() => expect(listUrl).toContain('search=fair+idea'));
});

function mockRecordedNotesFetch() {
  const urls: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url.includes('/images')) {
        return { ok: true, json: async () => ({ images: [], total: 0 }) };
      }
      if (!url.includes('/notes')) throw new Error(`unexpected fetch: ${url}`);
      urls.push(url);
      return { ok: true, json: async () => emptyNotesResponse() };
    }),
  );
  return urls;
}

// #4144: the URL's search value drives the field and list query after mount.
test('clearing the URL search clears the field and the next request omits search (#4144)', async () => {
  const urls = mockRecordedNotesFetch();
  renderPage('/notes?search=fair', <NavControls />);

  expect(await screen.findByDisplayValue('fair')).toBeDefined();
  await waitFor(() => expect(urls.some((url) => url.includes('search=fair'))).toBe(true));

  const before = urls.length;
  fireEvent.click(screen.getByRole('button', { name: 'Navigate to notes' }));

  await waitFor(() => expect(screen.getByLabelText('Search...')).toHaveValue(''));
  await waitFor(() => {
    const latest = urls.at(-1);
    expect(latest).toBeDefined();
    expect(new URL(latest as string, 'http://x').searchParams.has('search')).toBe(false);
  });
  const after = urls.slice(before);
  expect(after.length).toBeGreaterThan(0);
  for (const url of after) {
    expect(new URL(url, 'http://x').searchParams.get('search')).toBeNull();
  }
});

test('changing the URL search between deep-links updates the field and request (#4144)', async () => {
  const urls = mockRecordedNotesFetch();
  renderPage('/notes?search=fair', <NavControls />);

  expect(await screen.findByDisplayValue('fair')).toBeDefined();
  await waitFor(() => expect(urls.some((url) => url.includes('search=fair'))).toBe(true));

  const before = urls.length;
  fireEvent.click(screen.getByRole('button', { name: 'Navigate to tea' }));

  await waitFor(() => expect(screen.getByLabelText('Search...')).toHaveValue('tea'));
  await waitFor(() => {
    const latest = urls.at(-1);
    expect(new URL(latest as string, 'http://x').searchParams.get('search')).toBe('tea');
  });
  const after = urls.slice(before);
  expect(after.length).toBeGreaterThan(0);
  for (const url of after) {
    expect(new URL(url, 'http://x').searchParams.get('search')).toBe('tea');
  }
});

test('typing still filters after the debounce and is not reset by a re-render (#4144)', async () => {
  const urls = mockRecordedNotesFetch();
  renderPage('/notes', <RerenderControl />);
  await waitFor(() => expect(urls.length).toBeGreaterThan(0));

  fireEvent.change(screen.getByLabelText('Search...'), { target: { value: 'Coffee' } });
  expect(urls.some((url) => new URL(url, 'http://x').searchParams.get('search') === 'Coffee')).toBe(
    false,
  );

  await waitFor(
    () => {
      expect(
        urls.some((url) => new URL(url, 'http://x').searchParams.get('search') === 'Coffee'),
      ).toBe(true);
    },
    { timeout: 2000 },
  );

  fireEvent.click(screen.getByRole('button', { name: 'Rerender page' }));
  expect(screen.getByLabelText('Search...')).toHaveValue('Coffee');
});

// Issue #2704: a MUI Chip never wraps, so a long contact name made the note
// card -- and the page -- wider than a phone (reflow, WCAG 1.4.10). jsdom has no
// layout, so this pins the styles that let the chip shrink and wrap; the
// 320px overflow itself is asserted in e2e/mobileLayout.spec.ts.
test('a long contact name chip is allowed to wrap inside the note card', async () => {
  const longName = `Bartholomew ${'Featherstonehaugh-Worthington-Smythe '.repeat(3)}`.trim();
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      url.includes('/images')
        ? { ok: true, json: async () => ({ images: [], total: 0 }) }
        : {
            ok: true,
            json: async () => ({
              notes: [{ ...filedNote, contact: { ID: 5, firstname: longName, lastname: '' } }],
              next_cursor: '',
              limit: 25,
              total: 1,
            }),
          },
    ),
  );
  renderPage();

  const link = await screen.findByRole('link', { name: longName });
  expect(getComputedStyle(link).maxWidth).toBe('100%');
  expect(getComputedStyle(link).height).toBe('auto');
  const label = link.querySelector('.MuiChip-label') as HTMLElement;
  expect(getComputedStyle(label).whiteSpace).toBe('normal');
  expect(getComputedStyle(label).overflowWrap).toBe('anywhere');
});

// #2920: two notes with the same text gave their row actions the same
// accessible name ("Edit note …", "Add photos"). Each row's actions are
// described by that row's own date.
test('same-text notes: each row action is described by its own date (#2920)', async () => {
  const same = () => {
    const r = twoUnfiledNotesResponse();
    r.notes = r.notes.map((n) => ({ ...n, content: 'Same note', uuid: `n-${n.ID}` }));
    return r;
  };
  mockFetchByUrl({ '/notes?': same });
  renderPage();
  await waitFor(() => expect(screen.getAllByText('Same note')).toHaveLength(2));
  await waitFor(() =>
    expect(screen.getAllByRole('button', { name: 'Add photos' })).toHaveLength(2),
  );

  const edits = screen.getAllByRole('button', { name: /^Edit note/ });
  for (const buttons of [edits, screen.getAllByRole('button', { name: 'Add photos' })]) {
    const [a, b] = buttons.map((el) =>
      (el.getAttribute('aria-describedby') ?? '')
        .split(/\s+/)
        .map((id) => (id ? (document.getElementById(id)?.textContent?.trim() ?? '') : ''))
        .join(' ')
        .trim(),
    );
    expect(a).not.toBe('');
    expect(b).not.toBe('');
    expect(a).not.toBe(b);
  }
});

// #3164: an empty collection says what notes are for and offers a first-note
// action; the Unfiled inbox and the filtered-empty state stay plain sentences.
test('the empty notes state explains the page and its button opens the add dialog', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse, '/contacts': () => ({ contacts: [] }) });
  renderPage();

  const empty = await screen.findByTestId('notes-empty');
  expect(within(empty).getByText(NO_NOTES)).toBeDefined();
  fireEvent.click(within(empty).getByRole('button', { name: 'Write your first note' }));
  await waitFor(() => expect(screen.getByRole('dialog')).toBeDefined());
  expect(screen.getByLabelText('Content *')).toBeDefined();
});

test('the empty Unfiled inbox offers no add button', async () => {
  mockFetchByUrl({ '/notes?': emptyNotesResponse });
  renderPage();
  await screen.findByTestId('notes-empty');

  fireEvent.click(screen.getByRole('button', { name: 'Unfiled' }));
  await waitFor(() => expect(screen.getByText('No unfiled notes')).toBeDefined());
  expect(within(screen.getByTestId('notes-empty')).queryByRole('button')).toBeNull();
});
