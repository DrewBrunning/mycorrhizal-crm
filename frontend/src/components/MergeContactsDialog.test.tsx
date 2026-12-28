import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider, setDateFormatPreference } from '../DateFormatProvider';
import i18n from '../i18n/config';
import MergeContactsDialog from './MergeContactsDialog';

afterEach(cleanup);

function renderDialog(props: Partial<React.ComponentProps<typeof MergeContactsDialog>> = {}) {
  // Single-mode defaults only when not in pair mode — the discriminated union
  // forbids mixing the two, so the defaults must be mode-conditional.
  const merged = {
    open: true,
    onClose: vi.fn(),
    onMerged: vi.fn(),
    ...(props.pair
      ? {}
      : {
          currentContactId: 1,
          currentContactUid: 'alice-uid',
          currentContactName: 'Alice Anderson',
        }),
    ...props,
  } as React.ComponentProps<typeof MergeContactsDialog>;
  return render(
    <DateFormatProvider>
      <SnackbarProvider>
        <MergeContactsDialog {...merged} />
      </SnackbarProvider>
    </DateFormatProvider>,
  );
}

function mockFetchByUrl(handlers: Record<string, () => unknown>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      for (const [pattern, respond] of Object.entries(handlers)) {
        if (url.includes(pattern)) {
          return { ok: true, json: async () => respond() };
        }
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

const bobContactsResponse = () => ({
  contacts: [{ id: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' }],
  total: 1,
  page: 1,
  limit: 100,
});

// T101: the server search is deliberately broad (name, email, phone,
// address...), so a real response can include a contact whose displayed
// name contains none of what was typed -- e.g. Dana matched on a phone
// number or address, not her name. Carol's name does contain it.
const carolAndDanaContactsResponse = () => ({
  contacts: [
    { id: 2, uid: 'carol-uid', firstname: 'Carol', lastname: 'Smith' },
    { id: 3, uid: 'dana-uid', firstname: 'Dana', lastname: 'Lee' },
  ],
  total: 2,
  page: 1,
  limit: 100,
});

const emptyAssociationCounts = {
  notes: 0,
  activities: 0,
  reminders: 0,
  reminder_completions: 0,
  relationship_edges: 0,
  household_memberships: 0,
  circle_memberships: 0,
  tags: 0,
  life_events: 0,
  life_event_references: 0,
  field_values: 0,
  contact_sync_links: 0,
};

async function selectBob() {
  const input = await screen.findByLabelText('Merge into');
  // MUI's Autocomplete resets its internal input value on every render while
  // unfocused (see useAutocomplete's reset effect), which a bare
  // fireEvent.change never escapes in jsdom -- a real browser always fires
  // focus before input. Without this the dropdown silently falls back to
  // showing every option unfiltered.
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'Bob' } });
  const option = await screen.findByText('Bob Brown');
  fireEvent.click(option);
}

beforeEach(() => {
  mockFetchByUrl({ '/contacts?': bobContactsResponse });
});

afterEach(() => {
  vi.unstubAllGlobals();
});

test('renders the title and target-contact picker', async () => {
  renderDialog();

  expect(screen.getByText('Merge contacts')).toBeInTheDocument();
  await waitFor(() => expect(fetch).toHaveBeenCalled());
});

test('merge button is disabled until a target contact is selected', async () => {
  renderDialog();
  await waitFor(() => expect(fetch).toHaveBeenCalled());

  expect(screen.getByRole('button', { name: 'Merge' })).toBeDisabled();
});

test('selecting a target with no conflicts shows the no-conflicts message and enables merge', async () => {
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: {
        emails: [],
        phones: [],
        addresses: [],
        urls: [],
        impps: [],
        circles: [],
      },
      association_counts: emptyAssociationCounts,
    }),
  });

  renderDialog();
  await selectBob();

  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled();
});

test('handles a real backend response where empty Go slices serialize as null, not []', async () => {
  // Regression test: found by real-browser verification, not by the mocked
  // tests above (which all hand-wrote `[]`). A Go nil slice marshals to
  // JSON `null`, not `[]` -- omitempty does not change this. The preview
  // response's conflicts/field_value_conflicts (and every other slice/map
  // field) come back `null` whenever empty, and the dialog must not crash
  // spreading/mapping over them.
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: {
        emails: null,
        phones: null,
        addresses: null,
        urls: null,
        impps: null,
        circles: null,
      },
      association_counts: emptyAssociationCounts,
    }),
  });

  renderDialog();
  await selectBob();

  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled();
});

test('a successful merge closes the dialog and reports the keeper', async () => {
  // T94: handleCommit used to call onMerged without ever closing. The parent
  // navigates to /contacts/:keeperId, but that route renders the same
  // ContactDetailPage element, so the param change never unmounts the dialog
  // -- it stayed open over the keeper's page still holding the deleted loser.
  mockFetchByUrl({
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: { emails: [], phones: [], addresses: [], urls: [], impps: [], circles: [] },
      association_counts: emptyAssociationCounts,
    }),
    '/contacts/merge': () => ({ id: 2, uid: 'bob-uid' }),
    '/contacts?': bobContactsResponse,
  });

  const onClose = vi.fn();
  const onMerged = vi.fn();
  renderDialog({ onClose, onMerged });
  await selectBob();
  await screen.findByText('No conflicts to resolve. Ready to merge.');

  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(onMerged).toHaveBeenCalledWith(2));
  expect(onClose).toHaveBeenCalled();
});

test('a failed merge leaves the dialog open with the selection intact', async () => {
  // The other half of T94: closing on failure would throw away the user's
  // conflict answers, so only the success path closes.
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url.includes('/contacts/merge/preview')) {
        return {
          ok: true,
          json: async () => ({
            keep_id: 2,
            merge_id: 1,
            resolution: { emails: [], phones: [], addresses: [], urls: [], impps: [], circles: [] },
            association_counts: emptyAssociationCounts,
          }),
        };
      }
      if (url.includes('/contacts/merge')) {
        return { ok: false, status: 500, json: async () => ({ error: { message: 'boom' } }) };
      }
      return { ok: true, json: async () => bobContactsResponse() };
    }),
  );

  const onClose = vi.fn();
  const onMerged = vi.fn();
  renderDialog({ onClose, onMerged });
  await selectBob();
  await screen.findByText('No conflicts to resolve. Ready to merge.');

  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(onMerged).not.toHaveBeenCalled());
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.getByText('Merge contacts')).toBeInTheDocument();
});

test('a scalar conflict keeps merge disabled until resolved', async () => {
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: {
        emails: [],
        phones: [],
        addresses: [],
        urls: [],
        impps: [],
        circles: [],
        conflicts: [
          { field: 'firstname', label: 'First Name', keeper_value: 'Bob', loser_value: 'Robert' },
        ],
        field_value_conflicts: [],
      },
      association_counts: emptyAssociationCounts,
    }),
  });

  renderDialog();
  await selectBob();

  await screen.findByText('First name');
  const mergeButton = screen.getByRole('button', { name: 'Merge' });
  expect(mergeButton).toBeDisabled();

  fireEvent.click(screen.getByLabelText('Bob: Bob'));
  await waitFor(() => expect(mergeButton).not.toBeDisabled());
});

test('names conflicting fields in the UI language, and custom fields as the user named them', async () => {
  await i18n.changeLanguage('de');
  try {
    mockFetchByUrl({
      '/contacts?': bobContactsResponse,
      '/contacts/merge/preview': () => ({
        keep_id: 2,
        merge_id: 1,
        resolution: {
          emails: [],
          phones: [],
          addresses: [],
          urls: [],
          impps: [],
          circles: [],
          conflicts: [
            { field: 'job_title', label: 'Job Title', keeper_value: 'A', loser_value: 'B' },
            {
              field: 'cadence_policy',
              label: 'Stay-in-touch cadence',
              keeper_value: 'Every 30 days',
              loser_value: 'Every 60 days',
            },
          ],
          field_value_conflicts: [
            { field: 'def-1', label: 'Shoe Size', keeper_value: '"42"', loser_value: '"43"' },
          ],
        },
        association_counts: emptyAssociationCounts,
      }),
    });
    renderDialog({ pair: { a: aliceContact, b: bobContact } });

    expect(await screen.findByText('Position')).toBeInTheDocument();
    expect(screen.getByText('Kontaktkadenz')).toBeInTheDocument();
    expect(screen.getByText('Shoe Size')).toBeInTheDocument();
    expect(screen.queryByText('Job Title')).not.toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

// --- T101 strict client-side match ------------------------------------------

test('hides a server result whose displayed name does not contain the typed string', async () => {
  mockFetchByUrl({ '/contacts?': carolAndDanaContactsResponse });
  renderDialog();

  const input = await screen.findByLabelText('Merge into');
  // MUI's Autocomplete resets its internal input value on every render while
  // unfocused (see useAutocomplete's reset effect), which a bare
  // fireEvent.change never escapes in jsdom -- a real browser always fires
  // focus before input. Without this the dropdown silently falls back to
  // showing every option unfiltered.
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'car' } });

  await screen.findByText('Carol Smith');
  expect(screen.queryByText('Dana Lee')).not.toBeInTheDocument();
});

test('matching is case-insensitive', async () => {
  mockFetchByUrl({ '/contacts?': carolAndDanaContactsResponse });
  renderDialog();

  const input = await screen.findByLabelText('Merge into');
  // MUI's Autocomplete resets its internal input value on every render while
  // unfocused (see useAutocomplete's reset effect), which a bare
  // fireEvent.change never escapes in jsdom -- a real browser always fires
  // focus before input. Without this the dropdown silently falls back to
  // showing every option unfiltered.
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'CAROL' } });

  await screen.findByText('Carol Smith');
  expect(screen.queryByText('Dana Lee')).not.toBeInTheDocument();
});

test('shows a count of server matches the strict filter hid, without discarding them silently', async () => {
  mockFetchByUrl({ '/contacts?': carolAndDanaContactsResponse });
  renderDialog();

  const input = await screen.findByLabelText('Merge into');
  // MUI's Autocomplete resets its internal input value on every render while
  // unfocused (see useAutocomplete's reset effect), which a bare
  // fireEvent.change never escapes in jsdom -- a real browser always fires
  // focus before input. Without this the dropdown silently falls back to
  // showing every option unfiltered.
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'car' } });

  await screen.findByText('1 shown, 1 matched on other fields');
});

test('shows no hidden-match count when every server result still matches', async () => {
  mockFetchByUrl({ '/contacts?': carolAndDanaContactsResponse });
  renderDialog();

  const input = await screen.findByLabelText('Merge into');
  // MUI's Autocomplete resets its internal input value on every render while
  // unfocused (see useAutocomplete's reset effect), which a bare
  // fireEvent.change never escapes in jsdom -- a real browser always fires
  // focus before input. Without this the dropdown silently falls back to
  // showing every option unfiltered.
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'a' } }); // matches both Carol and Dana

  await screen.findByText('Carol Smith');
  expect(screen.getByText('Dana Lee')).toBeInTheDocument();
  expect(screen.queryByText(/matched on other fields/)).not.toBeInTheDocument();
});

// --- T93 pair mode ---------------------------------------------------------

const aliceContact = { ID: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Anderson' } as const;
const bobContact = { ID: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' } as const;

function previewBody(overrides: Record<string, unknown> = {}) {
  return {
    resolution: {
      emails: [],
      phones: [],
      addresses: [],
      urls: [],
      impps: [],
      circles: [],
      conflicts: [],
      field_value_conflicts: [],
    },
    association_counts: emptyAssociationCounts,
    ...overrides,
  };
}

function deferredPreviewFetch(contactsResponse: () => unknown = bobContactsResponse) {
  const pending: Array<{
    body: { keep_id: number; merge_id: number };
    resolve: (payload: unknown) => void;
    reject: (error: unknown) => void;
    fail: (status: number, message: string) => void;
  }> = [];
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => {
      if (url.includes('/contacts/merge/preview')) {
        const body = JSON.parse(String(init?.body)) as { keep_id: number; merge_id: number };
        return new Promise((resolve, reject) => {
          pending.push({
            body,
            resolve: (payload) => resolve({ ok: true, status: 200, json: async () => payload }),
            reject,
            fail: (status, message) =>
              resolve({
                ok: false,
                status,
                statusText: message,
                json: async () => ({ error: { code: 'INTERNAL_ERROR', message } }),
              }),
          });
        });
      }
      if (url.includes('/contacts/merge')) {
        return Promise.resolve({
          ok: true,
          status: 200,
          json: async () => ({ message: 'merged', contact: { id: 2 } }),
        });
      }
      if (url.includes('/contacts?')) {
        return Promise.resolve({ ok: true, status: 200, json: async () => contactsResponse() });
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  return pending;
}

function mockPairFetch(overrides: { mergeBody?: (body: unknown) => void } = {}) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (url.includes('/contacts/merge/preview')) {
        const body = JSON.parse(String(init?.body));
        return {
          ok: true,
          json: async () => ({
            keep_id: body.keep_id,
            merge_id: body.merge_id,
            resolution: { emails: [], phones: [], addresses: [], urls: [], impps: [], circles: [] },
            association_counts: emptyAssociationCounts,
          }),
        };
      }
      if (url.includes('/contacts/merge')) {
        overrides.mergeBody?.(JSON.parse(String(init?.body)));
        return { ok: true, json: async () => ({ message: 'merged', contact: { id: 2 } }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

test('pair mode renders both contacts and previews the default keeper (a)', async () => {
  mockPairFetch();
  renderDialog({ pair: { a: aliceContact, b: bobContact } });

  // Both contacts are offered as the keeper.
  expect(screen.getByLabelText('Keep Alice Anderson')).toBeInTheDocument();
  expect(screen.getByLabelText('Keep Bob Brown')).toBeInTheDocument();
  // Default keeper is pair.a (Alice), so the preview loads keep=1 merge=2.
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled());
});

test('pair mode swap reloads the preview with the swapped keeper and merges it', async () => {
  const mergeBodies: unknown[] = [];
  mockPairFetch({ mergeBody: (b) => mergeBodies.push(b) });
  const onClose = vi.fn();
  const onMerged = vi.fn();
  renderDialog({ pair: { a: aliceContact, b: bobContact }, onClose, onMerged });

  await screen.findByText('No conflicts to resolve. Ready to merge.');

  // Swap so Bob (b) is the keeper, Alice (a) the loser.
  fireEvent.click(screen.getByRole('button', { name: 'Swap' }));
  await waitFor(() => expect(screen.getByLabelText('Keep Bob Brown')).toBeChecked());

  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(onMerged).toHaveBeenCalledWith(2));
  expect(onClose).toHaveBeenCalled();
  await waitFor(() => expect(mergeBodies).toEqual([{ keep_id: 2, merge_id: 1, resolutions: {} }]));
});

// Issue #2666: `counts && (a || b || ...)` evaluated to the NUMBER 0 when every
// association count was zero, and JSX rendered that as a bare "0" above the
// buttons. The real server sends every count (all zero for contacts with
// nothing attached), so the fixture lists them all.
test('a merge with no associations renders no stray "0" and no summary', async () => {
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: { emails: [], phones: [], addresses: [], urls: [], impps: [], circles: [] },
      association_counts: {
        ...emptyAssociationCounts,
        attachments: 0,
        preferences: 0,
        external_identities: 0,
        external_activities: 0,
        cadence_policies: 0,
      },
    }),
  });

  renderDialog();
  await selectBob();
  await screen.findByText('No conflicts to resolve. Ready to merge.');

  const dialog = screen.getByRole('dialog');
  const walker = document.createTreeWalker(dialog, NodeFilter.SHOW_TEXT);
  const texts: string[] = [];
  for (let n = walker.nextNode(); n; n = walker.nextNode())
    texts.push((n.textContent ?? '').trim());
  expect(texts).not.toContain('0');
  expect(screen.queryByText(/This will move/)).not.toBeInTheDocument();
});

test('a merge that moves something still shows the association summary', async () => {
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: { emails: [], phones: [], addresses: [], urls: [], impps: [], circles: [] },
      association_counts: { ...emptyAssociationCounts, notes: 2 },
    }),
  });

  renderDialog();
  await selectBob();
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByText(/This will move 2 notes/)).toBeInTheDocument();
});

// Issue #2681: a conflicting birthday was offered as the stored ISO string.
test('a date conflict shows each value in the user date format', async () => {
  setDateFormatPreference('eu');
  mockFetchByUrl({
    '/contacts?': bobContactsResponse,
    '/contacts/merge/preview': () => ({
      keep_id: 2,
      merge_id: 1,
      resolution: {
        emails: [],
        phones: [],
        addresses: [],
        urls: [],
        impps: [],
        circles: [],
        conflicts: [
          {
            field: 'birthday',
            label: 'Birthday',
            keeper_value: '1990-04-02',
            loser_value: '--04-03',
          },
        ],
        field_value_conflicts: [],
      },
      association_counts: emptyAssociationCounts,
    }),
  });

  renderDialog();
  await selectBob();
  expect(await screen.findByLabelText(/02\.04\.1990/)).toBeInTheDocument();
  expect(screen.getByLabelText(/03\.04\./)).toBeInTheDocument();
  expect(screen.queryByLabelText(/1990-04-02/)).not.toBeInTheDocument();
});

// --- issue #4114: stale preview while a new preview is loading ---

test('Swap disables Merge until the new preview resolves', async () => {
  const pending = deferredPreviewFetch();
  renderDialog({ pair: { a: aliceContact, b: bobContact } });

  await waitFor(() => expect(pending).toHaveLength(1));
  expect(pending[0].body).toEqual({ keep_id: 1, merge_id: 2 });
  await act(async () => {
    pending[0].resolve(previewBody({ keep_id: 1, merge_id: 2 }));
  });
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: 'Swap' }));
  await waitFor(() => expect(pending).toHaveLength(2));
  expect(pending[1].body).toEqual({ keep_id: 2, merge_id: 1 });

  // While the swapped preview is pending, the old preview is gone, Merge is
  // disabled, and the loading indicator is shown.
  expect(screen.getByRole('button', { name: 'Merge' })).toBeDisabled();
  expect(screen.queryByText('No conflicts to resolve. Ready to merge.')).not.toBeInTheDocument();
  expect(screen.getByRole('progressbar')).toBeInTheDocument();

  await act(async () => {
    pending[1].resolve(
      previewBody({
        keep_id: 2,
        merge_id: 1,
        resolution: {
          emails: [],
          phones: [],
          addresses: [],
          urls: [],
          impps: [],
          circles: [],
          conflicts: [
            { field: 'firstname', label: 'First Name', keeper_value: 'Bob', loser_value: 'Alice' },
          ],
          field_value_conflicts: [],
        },
      }),
    );
  });
  await screen.findByText('First name');
  expect(screen.queryByText('No conflicts to resolve. Ready to merge.')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Merge' })).toBeDisabled();
  expect(screen.getByLabelText('Bob Brown: Bob')).toBeInTheDocument();
  expect(screen.getByLabelText('Alice Anderson: Alice')).toBeInTheDocument();
});

test('a late preview response after Swap does not overwrite the latest preview', async () => {
  const pending = deferredPreviewFetch();
  renderDialog({ pair: { a: aliceContact, b: bobContact } });
  await waitFor(() => expect(pending).toHaveLength(1));

  fireEvent.click(screen.getByRole('button', { name: 'Swap' }));
  await waitFor(() => expect(pending).toHaveLength(2));

  await act(async () => {
    pending[1].resolve(
      previewBody({
        keep_id: 2,
        merge_id: 1,
        resolution: {
          ...previewBody().resolution,
          conflicts: [
            { field: 'nickname', label: 'Nickname', keeper_value: 'Bobby', loser_value: 'Alice' },
          ],
        },
      }),
    );
  });
  await screen.findByText('Nickname');

  await act(async () => {
    pending[0].resolve(
      previewBody({
        keep_id: 1,
        merge_id: 2,
        resolution: {
          ...previewBody().resolution,
          conflicts: [
            { field: 'firstname', label: 'First Name', keeper_value: 'Alice', loser_value: 'Bob' },
          ],
        },
      }),
    );
  });
  expect(screen.getByText('Nickname')).toBeInTheDocument();
  expect(screen.queryByText('First name')).not.toBeInTheDocument();
});

test('a rejected preview after Swap shows the error and keeps Merge disabled', async () => {
  const pending = deferredPreviewFetch();
  renderDialog({ pair: { a: aliceContact, b: bobContact } });
  await waitFor(() => expect(pending).toHaveLength(1));

  await act(async () => {
    pending[0].resolve(previewBody({ keep_id: 1, merge_id: 2 }));
  });
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: 'Swap' }));
  await waitFor(() => expect(pending).toHaveLength(2));
  await act(async () => {
    pending[1].fail(500, 'Preview exploded');
  });

  await screen.findByText('Preview exploded');
  expect(screen.getByRole('button', { name: 'Merge' })).toBeDisabled();
  expect(screen.queryByText('No conflicts to resolve. Ready to merge.')).not.toBeInTheDocument();
});

test('Swap and keeper radios are disabled while the merge is committing', async () => {
  let resolveCommit!: (response: unknown) => void;
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      if (url.includes('/contacts/merge/preview')) {
        return Promise.resolve({
          ok: true,
          status: 200,
          json: async () => previewBody({ keep_id: 1, merge_id: 2 }),
        });
      }
      if (url.includes('/contacts/merge')) {
        return new Promise((resolve) => {
          resolveCommit = resolve;
        });
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  renderDialog({ pair: { a: aliceContact, b: bobContact } });
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  const swap = screen.getByRole('button', { name: 'Swap' });
  const keepAlice = screen.getByLabelText('Keep Alice Anderson');
  const keepBob = screen.getByLabelText('Keep Bob Brown');
  expect(swap).not.toBeDisabled();
  expect(keepAlice).not.toBeDisabled();
  expect(keepBob).not.toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
  await waitFor(() => expect(swap).toBeDisabled());
  expect(keepAlice).toBeDisabled();
  expect(keepBob).toBeDisabled();

  await act(async () => {
    resolveCommit({
      ok: true,
      status: 200,
      json: async () => ({ message: 'merged', contact: { id: 2 } }),
    });
  });
});

test('selecting another target in single mode clears the previous preview while the new one is pending', async () => {
  const pending = deferredPreviewFetch(() => ({
    contacts: [
      { id: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' },
      { id: 3, uid: 'carol-uid', firstname: 'Carol', lastname: 'Smith' },
    ],
    total: 2,
    page: 1,
    limit: 100,
  }));
  renderDialog();

  await selectBob();
  await waitFor(() => expect(pending).toHaveLength(1));
  expect(pending[0].body).toEqual({ keep_id: 2, merge_id: 1 });
  await act(async () => {
    pending[0].resolve(previewBody({ keep_id: 2, merge_id: 1 }));
  });
  await screen.findByText('No conflicts to resolve. Ready to merge.');
  expect(screen.getByRole('button', { name: 'Merge' })).not.toBeDisabled();

  const input = screen.getByLabelText('Merge into');
  fireEvent.focus(input);
  fireEvent.change(input, { target: { value: 'Carol' } });
  fireEvent.click(await screen.findByText('Carol Smith'));
  await waitFor(() => expect(pending).toHaveLength(2));
  expect(pending[1].body).toEqual({ keep_id: 3, merge_id: 1 });

  expect(screen.getByRole('button', { name: 'Merge' })).toBeDisabled();
  expect(screen.queryByText('No conflicts to resolve. Ready to merge.')).not.toBeInTheDocument();
  expect(screen.getByRole('progressbar')).toBeInTheDocument();

  await act(async () => {
    pending[1].resolve(previewBody({ keep_id: 3, merge_id: 1 }));
  });
  await screen.findByText('No conflicts to resolve. Ready to merge.');
});
