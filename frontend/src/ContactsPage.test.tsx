import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import './i18n/config';
import { getCurrentUser } from './api/admin';
import { type BulkOperationResult, runBulkOperation } from './api/bulkOperations';
import { listCircles } from './api/circles';
import { ApiError } from './api/client';
import {
  type ContactMergePreviewResponse,
  commitContactMerge,
  previewContactMerge,
} from './api/contactMerge';
import {
  type Contact,
  favoriteContact,
  getContactCounts,
  getContacts,
  unfavoriteContact,
} from './api/contacts';
import { type FieldDefinition, getFieldDefinitions } from './api/fieldDefinitions';
import {
  createSavedContactView,
  deleteSavedContactView,
  listSavedContactViews,
  type SavedContactView,
  updateSavedContactView,
} from './api/savedViews';
import { searchAll } from './api/search';
import { listTags } from './api/tags';
import ContactsPage from './ContactsPage';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import { expectNoA11yViolations } from './testSupport/axe';
import { makeContact, makeSearchResult } from './testSupport/factories';
import { UserFacingError } from './utils/userFacingError';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(cleanup);

vi.mock('./api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contacts')>();
  return {
    ...actual,
    getContacts: vi.fn(),
    getContactCounts: vi.fn(),
    favoriteContact: vi.fn(),
    unfavoriteContact: vi.fn(),
  };
});
vi.mock('./api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/circles')>();
  return { ...actual, listCircles: vi.fn() };
});
vi.mock('./api/tags', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/tags')>();
  return { ...actual, listTags: vi.fn() };
});
vi.mock('./api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/fieldDefinitions')>();
  return { ...actual, getFieldDefinitions: vi.fn() };
});
vi.mock('./api/savedViews', () => ({
  listSavedContactViews: vi.fn(),
  createSavedContactView: vi.fn(),
  updateSavedContactView: vi.fn(),
  deleteSavedContactView: vi.fn(),
}));
vi.mock('./api/admin', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/admin')>();
  return { ...actual, getCurrentUser: vi.fn() };
});
vi.mock('./api/bulkOperations', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/bulkOperations')>();
  return { ...actual, runBulkOperation: vi.fn() };
});
vi.mock('./api/search', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/search')>();
  return {
    ...actual,
    searchAll: vi.fn(async (q: string) => makeSearchResult({ query: q })),
  };
});
vi.mock('./api/contactMerge', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contactMerge')>();
  return {
    ...actual,
    previewContactMerge: vi.fn(),
    commitContactMerge: vi.fn(),
  };
});
vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, isAuthenticated: vi.fn(() => true) };
});

beforeEach(() => {
  vi.mocked(getContacts).mockReset();
  vi.mocked(getContactCounts).mockReset();
  vi.mocked(favoriteContact).mockReset();
  vi.mocked(unfavoriteContact).mockReset();
  vi.mocked(listCircles).mockReset();
  vi.mocked(listTags).mockReset();
  vi.mocked(getFieldDefinitions).mockReset();
  vi.mocked(listSavedContactViews).mockReset();
  vi.mocked(createSavedContactView).mockReset();
  vi.mocked(updateSavedContactView).mockReset();
  vi.mocked(deleteSavedContactView).mockReset();
  vi.mocked(getCurrentUser).mockReset();
  vi.mocked(runBulkOperation).mockReset();
  vi.mocked(searchAll).mockReset();
  vi.mocked(previewContactMerge).mockReset();
  vi.mocked(commitContactMerge).mockReset();

  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'fixture@example.com',
    username: 'fixture',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    enabled_contact_fields: null,
  });
  vi.mocked(getContactCounts).mockResolvedValue({
    all: 0,
    favorites: 0,
    has_contact_info: 0,
  });
  vi.mocked(listCircles).mockResolvedValue({
    circles: [],
    members: [],
    total: 0,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(listTags).mockResolvedValue({
    tags: [],
    contacts: [],
    total: 0,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [],
    total: 0,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(listSavedContactViews).mockResolvedValue([]);
  vi.mocked(searchAll).mockResolvedValue(makeSearchResult());
});

function contact(id: number, uid: string, firstname: string, isFavorite = false): Contact {
  // Rows assert the bare name; the fixture defaults add a nickname and the
  // primary email/phone line, which this suite tests separately.
  return makeContact({
    ID: id,
    uid,
    firstname,
    lastname: '',
    nickname: undefined,
    email: undefined,
    phone: undefined,
    is_favorite: isFavorite,
  });
}

function savedView(overrides: Partial<SavedContactView> = {}): SavedContactView {
  return {
    id: 'view-1',
    name: 'Saved view',
    search: '',
    circle: '',
    favorites: false,
    has_contact_info: false,
    include_archived: false,
    sort: 'name',
    order: 'asc',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

function circle(name: string) {
  return { id: `circle-${name}`, created_at: '', updated_at: '', name };
}

// FieldDefinition has required wire metadata the page ignores; fill it once so
// each test only spells out the fields it asserts on (#3510 removed `as never`).
function fieldDefinition(
  overrides: Partial<FieldDefinition> & Pick<FieldDefinition, 'id' | 'label' | 'key' | 'type'>,
): FieldDefinition {
  const base: FieldDefinition = {
    id: '',
    label: '',
    key: '',
    type: 'string',
    target: 'contact',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
  };
  return { ...base, ...overrides };
}

// #211: AnnouncerProvider's live region echoes the same "N selected" text
// (by design -- see the model comment block in App.tsx) once its 50ms
// debounce fires, so a plain screen.getByText/queryByText collides with it
// in any test that waits past that window. Scope to the visible bulk-action
// bar's copy specifically.
function selectedText(text: string) {
  return screen.queryAllByText(text).find((el) => !el.closest('[aria-live]'));
}

// Two pages at the default size of 50 (#2188): page one (offset 0) has Alice +
// Bob, page two (offset 50) has Carol; the server reports total 51.
function mockTwoPages() {
  vi.mocked(getContacts).mockImplementation((params) => {
    if (params?.offset) {
      return Promise.resolve({
        contacts: [contact(3, 'uid-3', 'Carol')],
        next_cursor: '',
        limit: 50,
        total: 51,
      });
    }
    return Promise.resolve({
      contacts: [contact(1, 'uid-1', 'Alice'), contact(2, 'uid-2', 'Bob')],
      next_cursor: 'cursor-1',
      limit: 50,
      total: 51,
    });
  });
}

// Exposes the router's current search string so tests can assert what the
// page wrote to the URL (reload/back keep the position, #2188).
function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location-search">{location.search}</div>;
}

function renderPage(initialEntry = '/contacts') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <Routes>
              <Route
                path="/contacts"
                element={
                  <>
                    <ContactsPage />
                    <LocationProbe />
                  </>
                }
              />
              <Route path="/contacts/:id" element={<div>CONTACT DETAIL PAGE</div>} />
              <Route path="/network" element={<div>NETWORK PAGE</div>} />
              <Route path="/map" element={<div>MAP PAGE</div>} />
            </Routes>
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </MemoryRouter>,
  );
}

test('a failed first-page fetch shows the error with a Try again, not a silently empty list (issue #1478)', async () => {
  silenceAppConsoleErrors();
  vi.mocked(getContacts).mockRejectedValueOnce(new UserFacingError('Contacts are unavailable'));
  vi.mocked(getContacts).mockResolvedValueOnce({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
  });
  renderPage();

  expect(await screen.findByText('Contacts are unavailable')).toBeInTheDocument();
  expect(screen.queryByText('Alice')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
  expect(await screen.findByText('Alice')).toBeInTheDocument();
  expect(screen.queryByText('Contacts are unavailable')).not.toBeInTheDocument();
});

test('changing page clears the selection (selection across pages is #2197)', async () => {
  mockTwoPages();
  renderPage();

  fireEvent.click(await screen.findByLabelText('Select Alice'));
  expect(selectedText('1 selected')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Go to next page' }));
  const carolBox = await screen.findByLabelText('Select Carol');
  expect(selectedText('1 selected')).toBeUndefined();
  expect(carolBox).not.toBeChecked();
});

test('shows the total count and requests page one at the default size of 50', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  expect(screen.getByText('1–50 of 51')).toBeInTheDocument();
  expect(getContacts).toHaveBeenLastCalledWith(
    expect.objectContaining({ limit: 50, offset: 0, includeTotal: true }),
  );
  // Nothing about the URL needs to change on page one.
  expect(screen.getByTestId('location-search')).toHaveTextContent('');
});

test('a pinned filter block adds its height to the scroll padding, and cleans up on unmount (WCAG 2.4.11)', async () => {
  mockTwoPages();
  const { unmount } = renderPage();
  await screen.findByLabelText('Select Alice');
  const block = screen.getByTestId('contacts-filter-block');
  vi.spyOn(window, 'getComputedStyle').mockImplementation(
    () => ({ position: 'sticky' }) as CSSStyleDeclaration,
  );
  vi.spyOn(block, 'getBoundingClientRect').mockReturnValue({ height: 120 } as DOMRect);
  act(() => {
    window.dispatchEvent(new Event('resize'));
  });
  expect(document.documentElement.style.scrollPaddingTop).toBe(
    'calc(var(--app-bar-height) + 120px)',
  );
  unmount();
  expect(document.documentElement.style.scrollPaddingTop).toBe('');
  vi.restoreAllMocks();
});

test('the next-page button writes ?page= to the URL and fetches that offset', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByRole('button', { name: 'Go to next page' }));

  await screen.findByLabelText('Select Carol');
  expect(screen.getByTestId('location-search')).toHaveTextContent('page=2');
  expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ limit: 50, offset: 50 }));
  expect(screen.getByText('51–51 of 51')).toBeInTheDocument();
});

test('a page and size in the URL are honoured on load (reload keeps position)', async () => {
  mockTwoPages();
  renderPage('/contacts?page=3&size=25');

  await screen.findByText('Carol');
  expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ limit: 25, offset: 50 }));
  expect(getContacts).not.toHaveBeenCalledWith(expect.objectContaining({ offset: 0 }));
});

test('an unsupported size or junk page in the URL falls back to defaults', async () => {
  mockTwoPages();
  renderPage('/contacts?page=abc&size=7');

  await screen.findByText('Alice');
  expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ limit: 50, offset: 0 }));
});

test('changing the page size writes ?size= and returns to page one', async () => {
  mockTwoPages();
  renderPage('/contacts?page=2');
  await screen.findByText('Carol');

  fireEvent.mouseDown(screen.getByLabelText('Contacts per page'));
  fireEvent.click(await screen.findByRole('option', { name: '25' }));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ limit: 25, offset: 0 })),
  );
  const search = screen.getByTestId('location-search').textContent ?? '';
  expect(search).toContain('size=25');
  expect(search).not.toContain('page=');
});

test('going back to page one drops ?page= from the URL', async () => {
  mockTwoPages();
  renderPage('/contacts?page=2');
  await screen.findByText('Carol');

  fireEvent.click(screen.getByRole('button', { name: 'Go to previous page' }));

  await screen.findByText('Alice');
  expect(screen.getByTestId('location-search').textContent).not.toContain('page=');
});

test('choosing the default page size drops ?size= from the URL', async () => {
  mockTwoPages();
  renderPage('/contacts?size=25');
  await screen.findByText('Alice');

  fireEvent.mouseDown(screen.getByLabelText('Contacts per page'));
  fireEvent.click(await screen.findByRole('option', { name: '50' }));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ limit: 50, offset: 0 })),
  );
  expect(screen.getByTestId('location-search').textContent).not.toContain('size=');
});

test('toggling Show archived returns to page one', async () => {
  mockTwoPages();
  renderPage('/contacts?page=2');
  await screen.findByText('Carol');

  fireEvent.click(screen.getByLabelText('Show archived'));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({ includeArchived: true, offset: 0 }),
    ),
  );
  expect(screen.getByTestId('location-search').textContent).not.toContain('page=');
});

test('changing a filter returns to page one', async () => {
  mockTwoPages();
  renderPage('/contacts?page=2');
  await screen.findByText('Carol');

  fireEvent.click(screen.getByLabelText('Show favourites'));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({ favorites: true, offset: 0 }),
    ),
  );
  expect(screen.getByTestId('location-search').textContent).not.toContain('page=');
});

test('a page past the end (stale link after deletes) jumps to the last page', async () => {
  vi.mocked(getContacts).mockImplementation((params) =>
    Promise.resolve(
      params?.offset
        ? params.offset >= 100
          ? { contacts: [], next_cursor: '', limit: 50, total: 51 }
          : {
              contacts: [contact(3, 'uid-3', 'Carol')],
              next_cursor: '',
              limit: 50,
              total: 51,
            }
        : {
            contacts: [contact(1, 'uid-1', 'Alice')],
            next_cursor: 'c',
            limit: 50,
            total: 51,
          },
    ),
  );
  renderPage('/contacts?page=9');

  expect(await screen.findByText('Carol')).toBeInTheDocument();
  expect(screen.getByTestId('location-search')).toHaveTextContent('page=2');
});

// #211: the live region is the one channel assistive tech has for the
// selection count -- the bulk-action bar appearing/disappearing is silent
// otherwise. announce() debounces 50ms before the region's text changes.
test('selecting a contact announces the count in the live region', async () => {
  mockTwoPages();
  renderPage();
  const aliceBox = await screen.findByLabelText('Select Alice');

  fireEvent.click(aliceBox);
  await waitFor(() => {
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('1 selected');
  });

  fireEvent.click(aliceBox);
  await waitFor(() => {
    expect(document.querySelector('[aria-live="polite"]')?.textContent).toBe('0 selected');
  });
});

test('select-all selects the contacts on the current page and clear empties the selection', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select all'));
  expect(selectedText('2 selected')).toBeInTheDocument();

  fireEvent.click(screen.getByText('Clear'));
  expect(selectedText('2 selected')).toBeUndefined();
});

test('a bulk tag add sends the selected VCardUIDs and nothing else', async () => {
  mockTwoPages();
  vi.mocked(runBulkOperation).mockResolvedValue({
    action: 'add_tag',
    total: 1,
    succeeded: 1,
    failed: 0,
    failures: [],
  } as BulkOperationResult);
  vi.mocked(listTags).mockResolvedValue({
    tags: [{ id: 't1', created_at: '', updated_at: '', name: 'vip' }],
    contacts: [],
    total: 0,
    next_cursor: '',
    limit: 100,
  });

  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.mouseDown(screen.getByLabelText('Tag…'));
  fireEvent.click(await screen.findByRole('option', { name: 'vip' }));
  fireEvent.click(screen.getByText('Add tag'));

  await waitFor(() =>
    expect(runBulkOperation).toHaveBeenCalledWith({
      action: 'add_tag',
      vcard_uids: ['uid-1'],
      tag_id: 't1',
    }),
  );
});

test('bulk delete asks for confirmation naming the count before running', async () => {
  mockTwoPages();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Delete'));

  expect(confirmSpy).toHaveBeenCalledWith(
    'Move 1 contact to the Trash? You can restore it until it is permanently deleted.',
  );
  expect(runBulkOperation).not.toHaveBeenCalled();
});

// handleBulk's catch block: the request itself throws (network error, 500,
// etc.), not just a partial per-item failure.
test('a bulk operation that throws alerts a generic error and leaves the selection in place', async () => {
  mockTwoPages();
  vi.mocked(runBulkOperation).mockRejectedValue(new UserFacingError('network down'));
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Archive'));

  await waitFor(() =>
    expect(alertSpy).toHaveBeenCalledWith('The bulk operation failed. Please try again.'),
  );
  // The catch block never reaches setSelectedUids(new Set()) -- the
  // selection survives so the user can retry without reselecting.
  expect(selectedText('1 selected')).toBeInTheDocument();
  alertSpy.mockRestore();
});

// The "partial success" branch: the request itself succeeds, but some rows
// failed server-side. That still alerts (so nothing fails silently) while
// clearing the selection and refetching, unlike the hard-failure catch above.
test('a bulk operation with per-row failures alerts the counts, clears selection, and refetches', async () => {
  mockTwoPages();
  vi.mocked(runBulkOperation).mockResolvedValue({
    action: 'archive',
    total: 1,
    succeeded: 0,
    failed: 1,
    failures: [{ vcard_uid: 'uid-1', reason: 'locked' }],
  } as BulkOperationResult);
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await screen.findByLabelText('Select Alice');
  const getContactsCallsBefore = vi.mocked(getContacts).mock.calls.length;

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Archive'));

  await waitFor(() => expect(alertSpy).toHaveBeenCalledWith('0 of 1 succeeded. 1 failed.'));
  // Unlike the hard-failure case, a partial success still clears the
  // selection and refetches.
  expect(selectedText('1 selected')).toBeUndefined();
  await waitFor(() =>
    expect(vi.mocked(getContacts).mock.calls.length).toBeGreaterThan(getContactsCallsBefore),
  );
  alertSpy.mockRestore();
});

test('bulk unarchive sends the unarchive action for the selected contacts', async () => {
  mockTwoPages();
  vi.mocked(runBulkOperation).mockResolvedValue({
    action: 'unarchive',
    total: 1,
    succeeded: 1,
    failed: 0,
    failures: [],
  } as BulkOperationResult);
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Unarchive'));

  await waitFor(() =>
    expect(runBulkOperation).toHaveBeenCalledWith({
      action: 'unarchive',
      vcard_uids: ['uid-1'],
      circle_id: undefined,
      tag_id: undefined,
    }),
  );
});

test('bulk Edit fields sends only the filled and cleared fields plus custom values', async () => {
  mockTwoPages();
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [
      fieldDefinition({ id: 'd1', label: 'Pronouns', key: 'pronouns', type: 'string' }),
    ],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(runBulkOperation).mockResolvedValue({
    action: 'update_fields',
    total: 1,
    succeeded: 1,
    failed: 0,
    failures: [],
  } as BulkOperationResult);
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Edit fields'));
  fireEvent.change(await screen.findByLabelText('Organisation'), {
    target: { value: 'Acme' },
  });
  fireEvent.click(screen.getByLabelText('Clear: Job title'));
  fireEvent.change(await screen.findByLabelText('Pronouns'), {
    target: { value: 'they/them' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Apply' }));

  await waitFor(() =>
    expect(runBulkOperation).toHaveBeenCalledWith({
      action: 'update_fields',
      vcard_uids: ['uid-1'],
      circle_id: undefined,
      tag_id: undefined,
      set: { organization: 'Acme' },
      clear: ['job_title'],
      custom_set: [{ field_definition_id: 'd1', value: 'they/them' }],
    }),
  );
  // The dialog closes once the operation finishes.
  await waitFor(() => expect(screen.queryByLabelText('Organisation')).toBeNull());
});

test('bulk Edit fields offers only contact custom fields, never organisation/place/pet ones (ADR 0043)', async () => {
  mockTwoPages();
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [
      fieldDefinition({ id: 'd1', label: 'Pronouns', key: 'pronouns', type: 'string' }),
      fieldDefinition({
        id: 'd2',
        label: 'Account number',
        key: 'acct',
        type: 'string',
        target: 'organisation',
      }),
    ],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
  renderPage();
  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Edit fields'));
  expect(await screen.findByLabelText('Pronouns')).toBeInTheDocument();
  expect(screen.queryByLabelText('Account number')).not.toBeInTheDocument();
});

test('bulk Edit fields still opens when custom fields fail to load, and Cancel closes it', async () => {
  mockTwoPages();
  vi.mocked(getFieldDefinitions).mockRejectedValue(new UserFacingError('down'));
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByText('Edit fields'));
  expect(await screen.findByLabelText('Organisation')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  await waitFor(() => expect(screen.queryByLabelText('Organisation')).toBeNull());
  expect(runBulkOperation).not.toHaveBeenCalled();
});

// Regression test: the row Checkbox sits inside a Card whose own onClick
// navigates to the contact's detail page. stopPropagation() on the
// Checkbox's onChange does nothing for the native click event that bubbles
// to the Card, so clicking the checkbox used to navigate away instead of
// selecting — confirmed in a real browser, not just here.
test("clicking a contact's checkbox selects it without navigating to its detail page", async () => {
  mockTwoPages();
  renderPage();
  const aliceBox = await screen.findByLabelText('Select Alice');

  fireEvent.click(aliceBox);

  expect(selectedText('1 selected')).toBeInTheDocument();
  expect(aliceBox).toBeChecked();
  expect(screen.queryByText('CONTACT DETAIL PAGE')).not.toBeInTheDocument();
});

test('clicking the contact row itself (not the checkbox) still navigates to its detail page', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByText('Alice'));

  expect(await screen.findByText('CONTACT DETAIL PAGE')).toBeInTheDocument();
});

test('changing the circle filter clears an in-progress selection', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [{ id: 'c1', created_at: '', updated_at: '', name: 'Friends' }],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });

  renderPage();
  const aliceBox = await screen.findByLabelText('Select Alice');
  fireEvent.click(aliceBox);
  expect(selectedText('1 selected')).toBeInTheDocument();

  // The filter swaps the visible contacts out from under the selection —
  // a stale "N selected" would let a bulk action (including delete) run
  // against contacts no longer on screen.
  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(await screen.findByRole('option', { name: 'Friends' }));

  await waitFor(() => expect(selectedText('1 selected')).toBeUndefined());
});

test('clearing the circle chip drops the filter and returns to page one', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [{ id: 'c1', created_at: '', updated_at: '', name: 'Friends' }],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  renderPage('/contacts?page=2');
  await screen.findByText('Carol');

  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(await screen.findByRole('option', { name: 'Friends' }));
  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ circle: 'Friends' })),
  );

  const chip = screen.getByText('Friends', { selector: '.MuiChip-label' });
  const deleteIcon = chip.parentElement?.querySelector('.MuiChip-deleteIcon');
  if (!deleteIcon) throw new Error('circle chip has no delete icon');
  fireEvent.click(deleteIcon);

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({ circle: '', offset: 0 }),
    ),
  );
});

test('typing a search term filters the list through the debounced URL param', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.change(screen.getByLabelText(/search contacts/i), {
    target: { value: 'ali' },
  });

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ search: 'ali' })),
  );
});

test('a single character does not trigger a filtered search', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  vi.useFakeTimers();
  try {
    fireEvent.change(screen.getByLabelText(/search contacts/i), {
      target: { value: 'a' },
    });

    // The two-character minimum means the single rune never becomes the URL
    // param, so the list keeps its unfiltered query — no refetch, no search
    // arg. Advance past the debounce instead of sleeping in real time.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(400);
    });
    expect(getContacts).toHaveBeenCalledTimes(1);
    expect(getContacts).not.toHaveBeenCalledWith(expect.objectContaining({ search: 'a' }));
  } finally {
    vi.useRealTimers();
  }
});

test('clearing the search field restores the unfiltered list', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  const field = screen.getByLabelText(/search contacts/i);
  fireEvent.change(field, { target: { value: 'ali' } });
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ search: 'ali' })),
  );

  fireEvent.change(field, { target: { value: '' } });

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ search: '' })),
  );
});

test('a search change clears an in-progress selection', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  expect(selectedText('1 selected')).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText(/search contacts/i), {
    target: { value: 'bob' },
  });

  await waitFor(() => expect(selectedText('1 selected')).toBeUndefined());
});

test('defaults to name (alphabetical) sort', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ sort: 'name', order: 'asc' }));
});

test('changing the sort control refetches with the chosen sort and direction', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.mouseDown(screen.getByLabelText('Sort'));
  fireEvent.click(
    await screen.findByRole('option', {
      name: 'Recently edited (newest first)',
    }),
  );

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(
      expect.objectContaining({ sort: 'updated_at', order: 'desc' }),
    ),
  );
});

test('changing the sort does not clear an in-progress selection', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  expect(selectedText('1 selected')).toBeInTheDocument();

  fireEvent.mouseDown(screen.getByLabelText('Sort'));
  fireEvent.click(
    await screen.findByRole('option', {
      name: 'Recently edited (newest first)',
    }),
  );

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(
      expect.objectContaining({ sort: 'updated_at', order: 'desc' }),
    ),
  );
  // Sorting reorders the list but not which contacts are visible — the
  // selection is still valid and must survive (T77 trap).
  expect(selectedText('1 selected')).toBeInTheDocument();
});

// --- T103 contact-info filter -----------------------------------------------

// #1788 (supersedes T103's default-on filter): the list shows every contact by
// default, matching Android; "Only with contact info" opts into the filter.
test('shows every contact by default (the contact-info filter is opt-in)', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: false }));
  expect(getContacts).not.toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: true }));
  // The switch is present and off (no filter).
  expect(screen.getByLabelText('Only with contact info')).not.toBeChecked();
});

// The switch is URL-persisted: turning it on writes has_contact_info=true and
// refetches with the filter.
test('toggling Only with contact info applies the filter and writes the URL param', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Only with contact info'));

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: true })),
  );
  expect(screen.getByLabelText('Only with contact info')).toBeChecked();
});

function renderAt(url: string) {
  return render(
    <MemoryRouter initialEntries={[url]}>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <Routes>
              <Route path="/contacts" element={<ContactsPage />} />
            </Routes>
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </MemoryRouter>,
  );
}

// URL round trip: a shared/reloaded link carrying has_contact_info=true must
// reproduce the filtered state -- the switch is checked and the server is asked
// for contactable contacts only.
test('a has_contact_info=true URL is honoured on load', async () => {
  vi.mocked(getContacts).mockImplementation((params) => {
    expect(params?.hasContactInfo).toBe(true);
    return Promise.resolve({
      contacts: [contact(1, 'uid-1', 'Alice')],
      next_cursor: '',
      limit: 10,
    });
  });
  renderAt('/contacts?has_contact_info=true');
  await screen.findByLabelText('Select Alice');
  expect(screen.getByLabelText('Only with contact info')).toBeChecked();
});

// Legacy links written while "Show all" was the switch (has_contact_info=false)
// keep meaning "everyone".
test('a legacy has_contact_info=false URL still shows everyone', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
  });
  renderAt('/contacts?has_contact_info=false');
  await screen.findByLabelText('Select Alice');
  expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: false }));
  expect(screen.getByLabelText('Only with contact info')).not.toBeChecked();
});

// T103: the hidden count is disclosed when the filter is on and the response
// says contacts were hidden -- the user who sees 340 must know the other 160
// were hidden, not lost.
test('renders the hidden count while the filter is active', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
    hidden_count: 2,
  });
  renderPage();
  await screen.findByLabelText('Select Alice');
  // Default is unfiltered, so even a (stale) hidden_count is not disclosed.
  expect(screen.queryByText(/hidden/i)).not.toBeInTheDocument();

  fireEvent.click(screen.getByLabelText('Only with contact info'));
  expect(await screen.findByText('2 contacts without contact info are hidden')).toBeInTheDocument();

  // Turning the filter off removes the line again.
  fireEvent.click(screen.getByLabelText('Only with contact info'));
  await waitFor(() =>
    expect(
      screen.queryByText('2 contacts without contact info are hidden'),
    ).not.toBeInTheDocument(),
  );
});

test('a hidden count of zero renders nothing', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
    hidden_count: 0,
  });
  renderPage();
  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByLabelText('Only with contact info'));
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: true })),
  );
  expect(screen.queryByText(/hidden/i)).not.toBeInTheDocument();
});

// T103 trap: toggling the contact-info filter swaps the visible set, so an
// in-progress bulk selection must be cleared -- a delete/archive applied to
// rows the user can no longer see is a real hazard, not a cosmetic one.
test('toggling the contact-info filter clears an in-progress selection', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  expect(selectedText('1 selected')).toBeInTheDocument();

  fireEvent.click(screen.getByLabelText('Only with contact info'));

  await waitFor(() => expect(selectedText('1 selected')).toBeUndefined());
});

// --- T92 bulk merge ----------------------------------------------------------
// Merge is a pairwise flow, not a one-verb-over-N-rows action: selecting
// exactly two contacts enables the bulk bar's Merge, which opens
// MergeContactsDialog in pair mode (neither selected row is privileged —
// the user picks the keeper). A successful merge clears the selection and
// refetches so the dead loser row can't linger.

const noConflictPreview: ContactMergePreviewResponse = {
  keep_id: 1,
  merge_id: 2,
  resolution: {
    emails: [],
    phones: [],
    addresses: [],
    urls: [],
    impps: [],
    resolved_scalars: {},
    conflicts: [],
    field_value_conflicts: [],
  },
  association_counts: {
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
    attachments: 0,
    preferences: 0,
    external_identities: 0,
    external_activities: 0,
    cadence_policies: 0,
  },
};

test('selecting exactly two contacts and merging opens the pair-mode dialog, then refreshes and clears', async () => {
  mockTwoPages();
  vi.mocked(previewContactMerge).mockImplementation(async (keepId, mergeId) => ({
    ...noConflictPreview,
    keep_id: keepId,
    merge_id: mergeId,
  }));
  vi.mocked(commitContactMerge).mockResolvedValue({
    message: 'merged',
    contact: {},
  });
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByLabelText('Select Bob'));
  expect(selectedText('2 selected')).toBeInTheDocument();

  // The bulk bar's Merge (only one matches — the dialog is not open yet).
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  // Pair mode: both contacts are offered as keeper candidates, neither
  // privileged (T92 step 2 — the whole point of the lift).
  const dialog = screen.getByRole('dialog');
  expect(within(dialog).getByText('Keep Alice')).toBeInTheDocument();
  expect(within(dialog).getByText('Keep Bob')).toBeInTheDocument();

  // No conflicts → the dialog's own Merge button enables once the preview
  // lands. Scope inside the dialog: the bulk bar's Merge button is still in
  // the DOM behind it.
  const dialogMerge = within(dialog).getByRole('button', { name: 'Merge' });
  await waitFor(() => expect(dialogMerge).not.toBeDisabled());
  fireEvent.click(dialogMerge);

  // Committed as Alice (the pair default keeper) swallowing Bob, then the
  // selection clears and the list refetches.
  await waitFor(() => expect(commitContactMerge).toHaveBeenCalledWith(1, 2, {}));
  await waitFor(() => expect(selectedText('2 selected')).toBeUndefined());
  expect(getContacts).toHaveBeenCalledTimes(2);
  expect(within(dialog).queryByText('Keep Alice')).not.toBeInTheDocument();
  // #2688: the merge ends with a status message naming the survivor.
  const note = await screen.findByText('Merged 2 contacts into Alice');
  expect(note.closest('[role="status"]')).not.toBeNull();
});

test('merging a pair with the second contact as keeper names that contact', async () => {
  mockTwoPages();
  vi.mocked(previewContactMerge).mockImplementation(async (keepId, mergeId) => ({
    ...noConflictPreview,
    keep_id: keepId,
    merge_id: mergeId,
  }));
  vi.mocked(commitContactMerge).mockResolvedValue({ message: 'merged', contact: {} });
  renderPage();
  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByLabelText('Select Bob'));
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  const dialog = screen.getByRole('dialog');
  fireEvent.click(within(dialog).getByText('Keep Bob'));
  const dialogMerge = within(dialog).getByRole('button', { name: 'Merge' });
  await waitFor(() => expect(dialogMerge).not.toBeDisabled());
  fireEvent.click(dialogMerge);

  await waitFor(() => expect(commitContactMerge).toHaveBeenCalledWith(2, 1, {}));
  expect(await screen.findByText('Merged 2 contacts into Bob')).toBeInTheDocument();
  // #2688: focus lands on the surviving contact's row, not on <body>.
  await waitFor(() => expect(screen.getByLabelText('Select Bob')).toHaveFocus());
});

// #2197: three or more selected contacts fold into one primary, one pair at a
// time through the same preview/commit endpoints as the pairwise flow.
test('merging three selected contacts picks a primary and folds the others in one by one (#2197)', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [
      contact(1, 'uid-1', 'Alice'),
      contact(2, 'uid-2', 'Bob'),
      contact(3, 'uid-3', 'Carol'),
    ],
    next_cursor: '',
    limit: 50,
  });
  vi.mocked(previewContactMerge).mockImplementation(async (keepId, mergeId) => ({
    ...noConflictPreview,
    keep_id: keepId,
    merge_id: mergeId,
  }));
  vi.mocked(commitContactMerge).mockResolvedValue({
    message: 'merged',
    contact: {},
  });
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByLabelText('Select Bob'));
  fireEvent.click(screen.getByLabelText('Select Carol'));
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  // Step 1: choose which contact survives. Pick Carol.
  const chooser = await screen.findByRole('dialog');
  fireEvent.click(within(chooser).getByRole('radio', { name: 'Carol' }));
  fireEvent.click(within(chooser).getByRole('button', { name: 'Continue' }));

  // Step 2/3: each other contact is merged into Carol (id 3).
  let dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('Merge 1 of 2')).toBeInTheDocument();
  let commit = within(dialog).getByRole('button', { name: 'Merge' });
  await waitFor(() => expect(commit).not.toBeDisabled());
  fireEvent.click(commit);
  await waitFor(() => expect(commitContactMerge).toHaveBeenCalledWith(3, 1, {}));

  await waitFor(() => expect(screen.getByText('Merge 2 of 2')).toBeInTheDocument());
  dialog = screen.getByRole('dialog');
  commit = within(dialog).getByRole('button', { name: 'Merge' });
  await waitFor(() => expect(commit).not.toBeDisabled());
  fireEvent.click(commit);
  await waitFor(() => expect(commitContactMerge).toHaveBeenCalledWith(3, 2, {}));

  // Done: dialog gone, selection cleared, list refetched.
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(selectedText('3 selected')).toBeUndefined();
  expect(getContacts).toHaveBeenCalledTimes(2);
  // #2688: the confirmation names the contact the others were merged into.
  expect(await screen.findByText('Merged 3 contacts into Carol')).toBeInTheDocument();
  await waitFor(() => expect(screen.getByLabelText('Select Carol')).toHaveFocus());
});

// Selection is keyed by VCardUID specifically so it survives pagination, and
// the merge resolves the pair from the *loaded* `contacts` array — so it must
// work across the page boundary too (Alice on page one, Carol on page two).
// T77 deliberately keeps the selection across a sort change while the sort's
// refetch may drop a selected row off the loaded page. That leaves the Merge
// button enabled (selectedCount === 2) pointing at rows `contacts` no longer
// carries — resolving must surface it, not silently do nothing.
test('a merge whose selected rows left the loaded page alerts and clears the stale selection', async () => {
  vi.mocked(getContacts).mockImplementation((params) => {
    if (params?.sort === 'updated_at') {
      return Promise.resolve({
        contacts: [contact(1, 'uid-1', 'Alice')],
        next_cursor: '',
        limit: 50,
      });
    }
    return Promise.resolve({
      contacts: [contact(1, 'uid-1', 'Alice'), contact(2, 'uid-2', 'Bob')],
      next_cursor: '',
      limit: 50,
    });
  });
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByLabelText('Select Alice'));
  fireEvent.click(screen.getByLabelText('Select Bob'));
  expect(selectedText('2 selected')).toBeInTheDocument();

  // The sort refetch replaces the loaded page with just Alice; the selection
  // survives it (T77), so Merge is enabled but Bob can't be resolved.
  fireEvent.mouseDown(screen.getByLabelText('Sort'));
  fireEvent.click(
    await screen.findByRole('option', {
      name: 'Recently edited (newest first)',
    }),
  );
  await waitFor(() => expect(selectedText('2 selected')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  expect(alertSpy).toHaveBeenCalledWith(expect.stringContaining('no longer visible'));
  await waitFor(() => expect(selectedText('2 selected')).toBeUndefined());
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  alertSpy.mockRestore();
});

// T111: the search field, filter toolbar and bulk-action bar are pinned above
// the scrolling list. Climb from an element to its nearest `position: sticky`
// ancestor (MUI's `sx` emits a CSS class, so this must use getComputedStyle,
// not a class/attribute selector) and assert the search field and the bulk
// bar share one sticky container that the contact cards do NOT live in.
function closestSticky(el: Element | null): Element | null {
  let cur: Element | null = el;
  while (cur) {
    if (getComputedStyle(cur).position === 'sticky') return cur;
    cur = cur.parentElement;
  }
  return null;
}

test('search, filters and bulk actions are pinned above the scrolling list (T111)', async () => {
  mockTwoPages();
  renderPage();

  const search = await screen.findByLabelText(/search contacts/i);
  const sticky = closestSticky(search);
  expect(sticky, 'search field must live inside a sticky container').not.toBeNull();

  // The bulk bar (its "Select all" is always visible once contacts load) shares
  // the same sticky container, so bulk actions stay reachable while scrolling.
  const selectAll = screen.getByLabelText('Select all');
  expect(closestSticky(selectAll)).toBe(sticky);

  // The contact cards are outside the sticky block — they are what scrolls.
  const alice = screen.getByLabelText('Select Alice');
  expect(closestSticky(alice)).not.toBe(sticky);
});

// --- Issue #173: favorites ------------------------------------------------

test('renders a filled star for a favorite and an outline star otherwise', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice', true), contact(2, 'uid-2', 'Bob', false)],
    next_cursor: '',
    limit: 10,
  });
  renderPage();

  await screen.findByLabelText('Select Alice');
  // The star buttons carry the per-contact aria-labels.
  const aliceStar = screen.getByRole('button', {
    name: 'Unmark Alice as favourite',
  });
  const bobStar = screen.getByRole('button', { name: 'Mark Bob as favourite' });
  expect(aliceStar).toBeInTheDocument();
  expect(bobStar).toBeInTheDocument();
  // #2536: the row's name is data; the marker is the e2e scan's contract.
  expect(screen.getByText('Alice')).toHaveAttribute('data-user-content');
});

test('clicking the star on a non-favorite POSTs to favorite and fills the star', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
  });
  vi.mocked(favoriteContact).mockResolvedValue({
    ID: 1,
    uid: 'uid-1',
    firstname: 'Alice',
    lastname: '',
    archived: false,
    is_favorite: true,
  });
  renderPage();

  await screen.findByLabelText('Select Alice');
  const star = screen.getByRole('button', { name: 'Mark Alice as favourite' });
  fireEvent.click(star);

  expect(favoriteContact).toHaveBeenCalledWith(1);
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Unmark Alice as favourite' })).toBeInTheDocument(),
  );
});

test('clicking the star on a favorite POSTs to unfavorite and empties the star', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice', true)],
    next_cursor: '',
    limit: 10,
  });
  vi.mocked(unfavoriteContact).mockResolvedValue({
    ID: 1,
    uid: 'uid-1',
    firstname: 'Alice',
    lastname: '',
    archived: false,
    is_favorite: false,
  });
  renderPage();

  await screen.findByLabelText('Select Alice');
  const star = screen.getByRole('button', { name: 'Unmark Alice as favourite' });
  fireEvent.click(star);

  expect(unfavoriteContact).toHaveBeenCalledWith(1);
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Mark Alice as favourite' })).toBeInTheDocument(),
  );
});

// handleToggleFavorite's catch block: the optimistic flip must roll back and
// the page must refetch so the star can't silently disagree with the server.
test('a failed favorite toggle rolls back the optimistic star and refetches', async () => {
  vi.mocked(getContacts).mockResolvedValueOnce({
    contacts: [contact(1, 'uid-1', 'Alice', false)],
    next_cursor: '',
    limit: 10,
  });
  vi.mocked(favoriteContact).mockRejectedValue(new UserFacingError('server exploded'));
  const alertSpy = vi.spyOn(window, 'alert').mockImplementation(() => {});
  renderPage();

  await screen.findByLabelText('Select Alice');
  // The refetch after failure re-resolves with the server's (unchanged) state.
  vi.mocked(getContacts).mockResolvedValueOnce({
    contacts: [contact(1, 'uid-1', 'Alice', false)],
    next_cursor: '',
    limit: 10,
  });

  fireEvent.click(screen.getByRole('button', { name: 'Mark Alice as favourite' }));

  await waitFor(() => expect(alertSpy).toHaveBeenCalledWith('Failed to update favourite'));
  // Rolled back to the non-favorite star, not left on the optimistic "filled" state.
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Mark Alice as favourite' })).toBeInTheDocument(),
  );
  expect(vi.mocked(getContacts).mock.calls.length).toBeGreaterThanOrEqual(2);
  alertSpy.mockRestore();
});

test('clicking the star does not navigate to the contact detail page', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 10,
  });
  vi.mocked(favoriteContact).mockResolvedValue({
    ID: 1,
    uid: 'uid-1',
    firstname: 'Alice',
    lastname: '',
    archived: false,
    is_favorite: true,
  });
  renderPage();

  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByRole('button', { name: 'Mark Alice as favourite' }));

  // The star click must stopPropagation: the row's card navigation must not fire.
  expect(screen.queryByText('CONTACT DETAIL PAGE')).not.toBeInTheDocument();
});

test('toggling the favorites switch refetches with favorites: true', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [],
    next_cursor: '',
    limit: 10,
  });
  renderPage();
  await screen.findByText('Show favourites');

  const favoritesSwitch = screen.getByLabelText('Show favourites');
  expect(favoritesSwitch).not.toBeChecked();
  fireEvent.click(favoritesSwitch);

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ favorites: true })),
  );
  expect(favoritesSwitch).toBeChecked();
});

// --- #1788 list density + phone layout ---------------------------------------

// jsdom has no matchMedia; MUI's useMediaQuery treats that as "no match", i.e.
// the desktop layout. `phone` makes every max-width query match, which is
// exactly `breakpoints.down('sm')`.
function setPhoneViewport(phone: boolean) {
  window.matchMedia = ((query: string) => ({
    matches: phone && query.includes('max-width'),
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia;
}

afterEach(() => {
  // @ts-expect-error -- restore jsdom's "no matchMedia" default
  delete window.matchMedia;
  vi.restoreAllMocks();
});

test('rows carry the primary email · phone line and tag chips (rendered from md up)', async () => {
  vi.mocked(listTags).mockResolvedValue({
    tags: [{ id: 't1', name: 'Climbing', created_at: '', updated_at: '' }],
    contacts: [{ id: 1, tag_id: 't1', contact_vcard_uid: 'uid-1' }],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [
      {
        ...contact(1, 'uid-1', 'Alice'),
        email: 'alice@example.com',
        phone: '+1 555-0101',
      },
      { ...contact(2, 'uid-2', 'Bob'), email: 'bob@example.com' },
      contact(3, 'uid-3', 'Carol'),
    ],
    next_cursor: '',
    limit: 10,
  });
  renderPage();
  await screen.findByLabelText('Select Alice');

  expect(screen.getByText('alice@example.com · +1 555-0101')).toBeInTheDocument();
  // A missing half does not leave a dangling separator.
  expect(screen.getByText('bob@example.com')).toBeInTheDocument();
  expect(await screen.findByText('Climbing')).toBeInTheDocument();
  // A contact with neither renders no secondary line at all.
  expect(screen.queryByText('·')).not.toBeInTheDocument();
});

test('phones: filters collapse behind one button, Import/Review move to an overflow menu, Add is a FAB', async () => {
  setPhoneViewport(true);
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  // None of the inline controls are in the page any more.
  expect(screen.queryByLabelText('Only with contact info')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Review duplicates' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Import' })).not.toBeInTheDocument();
  // Add Contact is still one tap away (the FAB carries the same accessible name).
  expect(screen.getByRole('button', { name: 'Add Contact' })).toBeInTheDocument();

  // The overflow menu holds Import and Review duplicates.
  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  expect(await screen.findByRole('menuitem', { name: 'Import' })).toBeInTheDocument();
  expect(screen.getByRole('menuitem', { name: 'Review duplicates' })).toBeInTheDocument();
  fireEvent.keyDown(screen.getByRole('menu'), { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('menu')).not.toBeInTheDocument());

  // The Filters dialog carries the five controls, and they still work.
  fireEvent.click(screen.getByRole('button', { name: 'Filters' }));
  const dialog = await screen.findByRole('dialog', { name: 'Filters' });
  expect(within(dialog).getByLabelText('Show archived')).toBeInTheDocument();
  expect(within(dialog).getByLabelText('Show favourites')).toBeInTheDocument();
  fireEvent.click(within(dialog).getByLabelText('Only with contact info'));
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: true })),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: 'Done' }));
  // The button now reports how many lenses are on.
  expect(await screen.findByRole('button', { name: 'Filters (1)' })).toBeInTheDocument();
});

test('wider screens keep the inline toolbar (no Filters button, no FAB)', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');
  expect(screen.queryByRole('button', { name: 'Filters' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'More actions' })).not.toBeInTheDocument();
  expect(screen.getAllByRole('button', { name: 'Add Contact' })).toHaveLength(1);
  expect(screen.getByLabelText('Only with contact info')).toBeInTheDocument();
});

test('phones: the overflow menu items and the FAB open their dialogs', async () => {
  setPhoneViewport(true);
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Import' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'More actions' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Review duplicates' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Add Contact' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
});

// #3164: an account with no contacts and no filters used to render nothing at
// all under the toolbar. It now explains the page and offers a first-contact
// action. A new account is never literally empty: it holds the user's own "Me"
// card, so that card alone counts as empty too.
const NO_CONTACTS =
  'No one else here yet. Contacts are the people you want to keep up with — add your first one, or import a vCard or CSV file.';

function mockNoContacts() {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [],
    next_cursor: '',
    limit: 50,
    total: 0,
  });
}

test('an empty account explains the page and its button opens the add dialog', async () => {
  mockNoContacts();
  renderPage();

  const empty = await screen.findByTestId('contacts-empty');
  expect(within(empty).getByText(NO_CONTACTS)).toBeInTheDocument();
  fireEvent.click(within(empty).getByRole('button', { name: 'Add your first contact' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
});

test('phones: the empty-state button is a 44px touch target', async () => {
  setPhoneViewport(true);
  mockNoContacts();
  renderPage();

  const empty = await screen.findByTestId('contacts-empty');
  const button = within(empty).getByRole('button', { name: 'Add your first contact' });
  expect(getComputedStyle(button).minHeight).toBe('44px');
});

test('a search with no matches shows the no-results line, not the empty state', async () => {
  mockNoContacts();
  vi.mocked(searchAll).mockImplementation(async (q: string) => makeSearchResult({ query: q }));
  renderPage('/contacts?search=zz');

  await waitFor(() => expect(screen.getByText('No results for "zz".')).toBeInTheDocument());
  expect(screen.queryByTestId('contacts-empty')).not.toBeInTheDocument();
});

test('an active filter with no matches does not show the empty state', async () => {
  mockNoContacts();
  renderPage('/contacts?has_contact_info=true');

  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ hasContactInfo: true })),
  );
  await waitFor(() => expect(screen.queryByTestId('contact-card')).not.toBeInTheDocument());
  expect(screen.queryByTestId('contacts-empty')).not.toBeInTheDocument();
});

test("an account holding only the user's own card still shows the empty state below it", async () => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'me', self_contact_vcard_uid: 'uid-me' }),
  );
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-me', 'Me')],
    next_cursor: '',
    limit: 50,
    total: 1,
  });
  renderPage();

  const empty = await screen.findByTestId('contacts-empty');
  expect(within(empty).getByText(NO_CONTACTS)).toBeInTheDocument();
  expect(screen.getByLabelText('Select Me')).toBeInTheDocument();
  localStorage.removeItem('user_info');
});

test('one contact that is not the own card shows no empty state', async () => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'me', self_contact_vcard_uid: 'uid-me' }),
  );
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(2, 'uid-ada', 'Ada')],
    next_cursor: '',
    limit: 50,
    total: 1,
  });
  renderPage();

  await screen.findByLabelText('Select Ada');
  expect(screen.queryByTestId('contacts-empty')).not.toBeInTheDocument();
  localStorage.removeItem('user_info');
});

// #3048: the page's primary actions live in the PageHeader beside the <h1>, not
// in the sticky filter surface where they read as filter controls (T111 keeps
// search + filters pinned with the list).
test('wider screens: Add/Import/Review render in the page header, filters stay with the list', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  const header = screen.getByTestId('page-header');
  expect(within(header).getByRole('heading', { level: 1, name: 'Contacts' })).toBeInTheDocument();
  expect(screen.getAllByRole('heading', { level: 1 })).toHaveLength(1);

  const actions = screen.getByTestId('page-header-actions');
  const add = within(actions).getByRole('button', { name: 'Add Contact' });
  const imp = within(actions).getByRole('button', { name: 'Import' });
  const review = within(actions).getByRole('button', { name: 'Review duplicates' });
  // Add is the primary (filled) action; Import and Review are secondary.
  expect(add).toHaveClass('MuiButton-contained');
  expect(imp).toHaveClass('MuiButton-outlined');
  expect(review).toHaveClass('MuiButton-outlined');
  for (const button of [add, imp, review]) expect(closestSticky(button)).toBeNull();

  const sticky = closestSticky(screen.getByLabelText(/search contacts/i));
  expect(sticky).not.toBeNull();
  expect(closestSticky(screen.getByLabelText('Only with contact info'))).toBe(sticky);
});

// #3844: List / Network / Map are views over the same contacts. The switcher
// lives in the #3048 page-header slot (not above the header), each view is a
// router link, and only the current view carries aria-current="page".
test('the page-header view switcher links List, Network and Map with List current', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  const header = screen.getByTestId('page-header');
  const group = within(header).getByRole('group', { name: 'People views' });
  const list = within(group).getByRole('link', { name: 'List' });
  const network = within(group).getByRole('link', { name: 'Network' });
  const map = within(group).getByRole('link', { name: 'Map' });
  expect(list).toHaveAttribute('href', '/contacts');
  expect(list).toHaveAttribute('aria-current', 'page');
  expect(network).toHaveAttribute('href', '/network');
  expect(network).not.toHaveAttribute('aria-current');
  expect(map).toHaveAttribute('href', '/map');
  expect(map).not.toHaveAttribute('aria-current');
  for (const link of [list, network, map]) {
    // These are links, not toggle buttons with a second selection state.
    expect(link).not.toHaveAttribute('aria-pressed');
  }
  expect(within(group).getAllByRole('link')).toHaveLength(3);

  await expectNoA11yViolations();
});

test('choosing Network from Contacts navigates to /network', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByRole('link', { name: 'Network' }));
  expect(await screen.findByText('NETWORK PAGE')).toBeInTheDocument();
});

test('choosing Map from Contacts navigates to /map', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');

  fireEvent.click(screen.getByRole('link', { name: 'Map' }));
  expect(await screen.findByText('MAP PAGE')).toBeInTheDocument();
});

// --- Issue #3255: count-bearing quick-filter pills -------------------------

test('count pills show the three totals and toggle the existing filter state', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice'), contact(2, 'uid-2', 'Bob')],
    next_cursor: '',
    limit: 50,
    total: 2,
  });
  vi.mocked(getContactCounts).mockResolvedValue({
    all: 2,
    favorites: 1,
    has_contact_info: 1,
  });

  renderPage();
  await screen.findByText('Alice');

  const all = await screen.findByRole('button', { name: 'All 2' });
  expect(all).toHaveAttribute('aria-pressed', 'true');
  expect(screen.getByRole('button', { name: 'Favourites 1' })).toHaveAttribute(
    'aria-pressed',
    'false',
  );
  expect(screen.getByRole('button', { name: 'Has contact info 1' })).toHaveAttribute(
    'aria-pressed',
    'false',
  );

  fireEvent.click(screen.getByRole('button', { name: 'Favourites 1' }));
  await waitFor(() =>
    expect(screen.getByTestId('location-search').textContent).toContain('favorites=true'),
  );
  expect(getContacts).toHaveBeenLastCalledWith(
    expect.objectContaining({ favorites: true, offset: 0 }),
  );
  expect(screen.getByRole('button', { name: 'Favourites 1' })).toHaveAttribute(
    'aria-pressed',
    'true',
  );

  fireEvent.click(screen.getByRole('button', { name: 'Has contact info 1' }));
  await waitFor(() =>
    expect(screen.getByTestId('location-search').textContent).toContain('has_contact_info=true'),
  );

  fireEvent.click(screen.getByRole('button', { name: 'All 2' }));
  await waitFor(() => {
    const search = screen.getByTestId('location-search').textContent ?? '';
    expect(search).not.toContain('favorites=true');
    expect(search).not.toContain('has_contact_info=true');
  });
  expect(getContacts).toHaveBeenLastCalledWith(
    expect.objectContaining({ favorites: false, hasContactInfo: false, offset: 0 }),
  );
});

test('a zero-count pill is disabled and still shows 0', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 50,
    total: 1,
  });
  vi.mocked(getContactCounts).mockResolvedValue({ all: 1, favorites: 0, has_contact_info: 1 });

  renderPage();
  await screen.findByText('Alice');
  const favorites = await screen.findByRole('button', { name: 'Favourites 0' });
  expect(favorites).toBeDisabled();
});

test('counts without numbers while loading or after an error', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 50,
    total: 1,
  });
  vi.mocked(getContactCounts).mockRejectedValue(new UserFacingError('Counts unavailable'));

  renderPage();
  await screen.findByText('Alice');
  expect(await screen.findByRole('button', { name: 'All' })).toBeInTheDocument();
  expect(
    screen.queryByRole('button', { name: /^(All|Favorites|Has contact info) \d+$/ }),
  ).toBeNull();
});

test('favoriting a row refetches the counts', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact(1, 'uid-1', 'Alice')],
    next_cursor: '',
    limit: 50,
    total: 1,
  });
  vi.mocked(getContactCounts).mockResolvedValue({ all: 1, favorites: 0, has_contact_info: 1 });
  vi.mocked(favoriteContact).mockResolvedValue(contact(1, 'uid-1', 'Alice', true));

  renderPage();
  await screen.findByText('Alice');
  await waitFor(() => expect(getContactCounts).toHaveBeenCalledTimes(1));

  fireEvent.click(screen.getByRole('button', { name: 'Mark Alice as favourite' }));
  await waitFor(() => expect(getContactCounts).toHaveBeenCalledTimes(2));
});

test('phones: the page header carries the view switcher but not the desktop action buttons (FAB + overflow menu instead)', async () => {
  setPhoneViewport(true);
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');
  expect(
    within(screen.getByTestId('page-header')).getByRole('heading', { level: 1 }),
  ).toBeInTheDocument();
  const actions = screen.getByTestId('page-header-actions');
  expect(within(actions).getByRole('group', { name: 'People views' })).toBeInTheDocument();
  for (const name of ['Add Contact', 'Import', 'Review duplicates']) {
    expect(within(actions).queryByRole('button', { name })).toBeNull();
  }
});

// --- Issue #3835: saved contact-list views -----------------------------------

test('saving the current filter+sort creates a named view and applying it re-applies the same criteria', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('Family')],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  const created = savedView({
    id: 'view-family',
    name: 'Favorites in Family',
    circle: 'Family',
    favorites: true,
    sort: 'updated_at',
    order: 'desc',
  });
  vi.mocked(createSavedContactView).mockResolvedValue(created);
  vi.mocked(listSavedContactViews).mockResolvedValue([
    savedView({ id: 'existing-view', name: 'Zzz existing' }),
  ]);

  renderPage('/contacts?favorites=true&sort=updated_at&order=desc');
  await screen.findByLabelText('Select Alice');

  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));
  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ circle: 'Family' })),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Save view' }));
  const dialog = await screen.findByRole('dialog');
  const nameInput = within(dialog).getByLabelText('View name');
  fireEvent.change(nameInput, { target: { value: 'Favorites in Family' } });
  fireEvent.keyDown(nameInput, { key: 'Enter' });

  await waitFor(() =>
    expect(createSavedContactView).toHaveBeenCalledWith({
      name: 'Favorites in Family',
      search: '',
      circle: 'Family',
      favorites: true,
      has_contact_info: false,
      include_archived: false,
      sort: 'updated_at',
      order: 'desc',
    }),
  );
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  const chip = await screen.findByRole('button', { name: 'Favorites in Family' });

  // Change the active lens away from the saved one, then apply the view back.
  fireEvent.click(screen.getByLabelText('Show favourites'));
  fireEvent.mouseDown(screen.getByLabelText('Sort'));
  fireEvent.click(await screen.findByRole('option', { name: 'Name (A–Z)' }));
  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({ favorites: false, sort: 'name', order: 'asc' }),
    ),
  );
  expect(chip).toHaveAttribute('aria-pressed', 'false');

  fireEvent.click(screen.getByRole('button', { name: 'Favorites in Family' }));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({
        circle: 'Family',
        favorites: true,
        sort: 'updated_at',
        order: 'desc',
      }),
    ),
  );
  expect(screen.getByLabelText('Show favourites')).toBeChecked();
  expect(screen.getByRole('button', { name: 'Favorites in Family' })).toHaveAttribute(
    'aria-pressed',
    'true',
  );
});

test('renaming a saved view updates that view and keeps its stored criteria', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('Family')],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  const view = savedView({
    id: 'view-1',
    name: 'Family favorites',
    circle: 'Family',
    favorites: true,
    sort: 'updated_at',
    order: 'desc',
  });
  vi.mocked(listSavedContactViews).mockResolvedValue([
    view,
    savedView({ id: 'view-2', name: 'Another view' }),
  ]);
  vi.mocked(updateSavedContactView).mockResolvedValue({ ...view, name: 'Family regulars' });

  renderPage();
  await screen.findByRole('button', { name: 'Family favorites' });

  fireEvent.click(screen.getByRole('button', { name: 'Actions for Family favorites' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Rename' }));
  const dialog = await screen.findByRole('dialog');
  const input = within(dialog).getByLabelText('View name');
  expect(input).toHaveValue('Family favorites');
  fireEvent.change(input, { target: { value: 'Family regulars' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(updateSavedContactView).toHaveBeenCalledWith('view-1', {
      name: 'Family regulars',
      search: '',
      circle: 'Family',
      favorites: true,
      has_contact_info: false,
      include_archived: false,
      sort: 'updated_at',
      order: 'desc',
    }),
  );
  expect(await screen.findByRole('button', { name: 'Family regulars' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Family favorites' })).not.toBeInTheDocument();
});

test('deleting a saved view removes it from the list', async () => {
  mockTwoPages();
  const view = savedView({ id: 'view-1', name: 'Recent people' });
  vi.mocked(listSavedContactViews).mockResolvedValue([view]);
  vi.mocked(deleteSavedContactView).mockResolvedValue(undefined);

  renderPage();
  await screen.findByRole('button', { name: 'Recent people' });

  fireEvent.click(screen.getByRole('button', { name: 'Actions for Recent people' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Delete' }));

  await waitFor(() => expect(deleteSavedContactView).toHaveBeenCalledWith('view-1'));
  await waitFor(() =>
    expect(screen.queryByRole('button', { name: 'Recent people' })).not.toBeInTheDocument(),
  );
});

test('a duplicate saved-view name shows the translated server reason in the dialog', async () => {
  mockTwoPages();
  vi.mocked(createSavedContactView).mockRejectedValue(
    new ApiError(
      'Saved view already exists',
      'ALREADY_EXISTS',
      409,
      undefined,
      undefined,
      'contact_saved_view_already_exists',
    ),
  );

  renderPage();
  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByRole('button', { name: 'Save view' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('View name'), {
    target: { value: 'Existing view' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  expect(await within(dialog).findByText('Saved view already exists')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
});

test('a saved-views fetch failure hides the views without blocking the contact list', async () => {
  mockTwoPages();
  vi.mocked(listSavedContactViews).mockRejectedValue(new Error('views down'));

  renderPage();
  await screen.findByLabelText('Select Alice');
  expect(screen.getByRole('button', { name: 'Save view' })).toBeInTheDocument();
  expect(screen.queryByText('views down')).not.toBeInTheDocument();
});

test('a failed saved-view delete reports the error and keeps the view', async () => {
  mockTwoPages();
  const view = savedView({ id: 'view-1', name: 'Keep me' });
  vi.mocked(listSavedContactViews).mockResolvedValue([view]);
  vi.mocked(deleteSavedContactView).mockRejectedValue(new Error('server down'));

  renderPage();
  await screen.findByRole('button', { name: 'Keep me' });
  fireEvent.click(screen.getByRole('button', { name: 'Actions for Keep me' }));
  fireEvent.click(await screen.findByRole('menuitem', { name: 'Delete' }));

  expect(await screen.findByText("Couldn't delete view")).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Keep me' })).toBeInTheDocument();
});

test('applying a saved view restores its stored search, archived and contact-info filters', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('Family')],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(listSavedContactViews).mockResolvedValue([
    savedView({
      id: 'view-all',
      name: 'Searchable archived',
      search: 'ada',
      circle: 'Family',
      has_contact_info: true,
      include_archived: true,
      sort: 'name',
      order: 'desc',
    }),
  ]);

  renderPage('/contacts?page=2');
  await waitFor(() => expect(listCircles).toHaveBeenCalled());
  fireEvent.click(await screen.findByRole('button', { name: 'Searchable archived' }));

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({
        search: 'ada',
        circle: 'Family',
        favorites: false,
        hasContactInfo: true,
        includeArchived: true,
        sort: 'name',
        order: 'desc',
        offset: 0,
      }),
    ),
  );
  const search = screen.getByTestId('location-search').textContent ?? '';
  expect(search).toContain('search=ada');
  expect(search).toContain('has_contact_info=true');
  expect(search).not.toContain('favorites=');
  expect(search).toContain('sort=name');
  expect(search).toContain('order=desc');
  expect(screen.getByLabelText('Show archived')).toBeChecked();
  expect(screen.getByLabelText('Only with contact info')).toBeChecked();
});

test('a saved circle that exists is applied once the circles list finishes loading', async () => {
  mockTwoPages();
  let resolveCircles!: (value: {
    circles: ReturnType<typeof circle>[];
    members: [];
    total: number;
    next_cursor: string;
    limit: number;
  }) => void;
  vi.mocked(listCircles).mockImplementation(
    () =>
      new Promise((resolve) => {
        resolveCircles = resolve;
      }),
  );
  vi.mocked(listSavedContactViews).mockResolvedValue([
    savedView({ id: 'view-family', name: 'Pending existing circle', circle: 'Family' }),
  ]);

  renderPage();
  fireEvent.click(await screen.findByRole('button', { name: 'Pending existing circle' }));
  expect(getContacts).not.toHaveBeenCalledWith(expect.objectContaining({ circle: 'Family' }));

  await act(async () => {
    resolveCircles({
      circles: [circle('Family')],
      members: [],
      total: 1,
      next_cursor: '',
      limit: 100,
    });
  });
  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(expect.objectContaining({ circle: 'Family' })),
  );
  expect(screen.queryByTestId('saved-view-notice')).not.toBeInTheDocument();
});

test('canceling the save-view dialog does not create a view', async () => {
  mockTwoPages();
  renderPage();
  await screen.findByLabelText('Select Alice');
  fireEvent.click(screen.getByRole('button', { name: 'Save view' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('View name'), {
    target: { value: 'Discarded view' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(createSavedContactView).not.toHaveBeenCalled();
});

test('a saved circle is re-checked when the circles list finishes loading', async () => {
  mockTwoPages();
  let resolveCircles!: (value: {
    circles: ReturnType<typeof circle>[];
    members: [];
    total: number;
    next_cursor: string;
    limit: number;
  }) => void;
  vi.mocked(listCircles).mockImplementation(
    () =>
      new Promise((resolve) => {
        resolveCircles = resolve;
      }),
  );
  const view = savedView({
    id: 'view-pending',
    name: 'Pending circle view',
    circle: 'Gone Circle',
  });
  vi.mocked(listSavedContactViews).mockResolvedValue([view]);

  renderPage();
  const chip = await screen.findByRole('button', { name: 'Pending circle view' });
  fireEvent.click(chip);
  await act(async () => {
    resolveCircles({ circles: [], members: [], total: 0, next_cursor: '', limit: 100 });
  });

  expect(await screen.findByTestId('saved-view-notice')).toHaveTextContent('Gone Circle');
  expect(getContacts).not.toHaveBeenCalledWith(expect.objectContaining({ circle: 'Gone Circle' }));
});

test('applying a saved view whose circle was deleted drops the circle and shows a notice', async () => {
  mockTwoPages();
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('Family')],
    members: [],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  const view = savedView({
    id: 'view-stale',
    name: 'Gone circle favorites',
    circle: 'Gone Circle',
    favorites: true,
    sort: 'updated_at',
    order: 'desc',
  });
  vi.mocked(listSavedContactViews).mockResolvedValue([view]);

  renderPage();
  await waitFor(() => expect(listCircles).toHaveBeenCalled());
  const chip = await screen.findByRole('button', { name: 'Gone circle favorites' });
  fireEvent.click(chip);

  await waitFor(() =>
    expect(getContacts).toHaveBeenLastCalledWith(
      expect.objectContaining({
        circle: '',
        favorites: true,
        sort: 'updated_at',
        order: 'desc',
      }),
    ),
  );
  const notice = await screen.findByTestId('saved-view-notice');
  expect(notice).toHaveTextContent('Gone Circle');
  expect(notice).toHaveTextContent(/no longer exists/);
  expect(screen.queryByTestId('saved-view-notice')).not.toHaveTextContent('Family');
});
