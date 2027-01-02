import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import {
  type ContactSubscription,
  createContactSubscription,
  deleteContactSubscription,
  getContactSubscriptions,
  syncContactSubscription,
  updateContactSubscription,
} from '../api/contactSubscriptions';
import { attemptDismiss, DISMISSALS, deferred } from '../testSupport/dialogDismiss';
import { formatLocalDate } from '../timeFormat';
import { UserFacingError } from '../utils/userFacingError';
import ContactSyncSettings from './ContactSyncSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

vi.mock('../api/contactSubscriptions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contactSubscriptions')>();
  return {
    ...actual,
    getContactSubscriptions: vi.fn(),
    createContactSubscription: vi.fn(),
    updateContactSubscription: vi.fn(),
    deleteContactSubscription: vi.fn(),
    syncContactSubscription: vi.fn(),
  };
});

function sub(overrides: Partial<ContactSubscription> = {}): ContactSubscription {
  return {
    id: 1,
    name: 'Personal',
    url: 'https://dav.example.com/addressbooks/me/contacts/',
    username: '',
    has_password: false,
    sync_enabled: true,
    last_synced_at: null,
    last_sync_status: '',
    last_sync_error: '',
    created_at: '2026-01-01T00:00:00Z',
    last_attempt_at: null,
    last_success_at: null,
    last_failure_at: null,
    consecutive_failures: 0,
    incident_first_failure_at: null,
    last_run_duration_ms: null,
    last_run_stats: {},
    terminal_failure_at: null,
    terminal_reason: '',
    pending_conflicts: 0,
    ...overrides,
  };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-07-15T12:00:00Z'));
  vi.mocked(getContactSubscriptions).mockReset();
  vi.mocked(createContactSubscription).mockReset();
  vi.mocked(updateContactSubscription).mockReset();
  vi.mocked(deleteContactSubscription).mockReset();
  vi.mocked(syncContactSubscription).mockReset();
});

test('shows the empty state when no address books are connected', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  render(<ContactSyncSettings />);

  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );
});

test('adding an address book creates it and triggers an immediate sync', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  const created = sub({ id: 5, name: 'Family', url: 'https://dav.example.com/ab/family/' });
  vi.mocked(createContactSubscription).mockResolvedValue(created);
  vi.mocked(syncContactSubscription).mockResolvedValue({
    message: 'ok',
    created: 4,
    updated: 0,
    archived: 0,
    skipped: 0,
  });

  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Family' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://dav.example.com/ab/family/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createContactSubscription).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'Family' }),
    ),
  );
  await waitFor(() => expect(syncContactSubscription).toHaveBeenCalledWith(5));
  await waitFor(() => expect(screen.getByText(/sync complete: 4 created/i)).toBeInTheDocument());
});

test('editing an address book prefills the form and saves via update', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 7, name: 'Personal' })]);
  vi.mocked(updateContactSubscription).mockResolvedValue(sub({ id: 7, name: 'Renamed' }));

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Personal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /edit/i }));
  const nameInput = screen.getByLabelText('Name *') as HTMLInputElement;
  expect(nameInput.value).toBe('Personal');
  fireEvent.change(nameInput, { target: { value: 'Renamed' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateContactSubscription).toHaveBeenCalledWith(
      7,
      expect.objectContaining({ name: 'Renamed' }),
    ),
  );
});

test('a sync failure surfaces the error instead of throwing', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 2, name: 'Broken' })]);
  vi.mocked(syncContactSubscription).mockRejectedValue(
    new UserFacingError('address book not found'),
  );

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));
  await waitFor(() => expect(screen.getByText('address book not found')).toBeInTheDocument());
});

test('surfaces a terminal-failure notice (INT-04) with the actionable message and staleness', async () => {
  const fortyDaysAgo = new Date(Date.now() - 40 * 86_400_000).toISOString();
  vi.mocked(getContactSubscriptions).mockResolvedValue([
    sub({
      name: 'Stale book',
      last_sync_status: 'error',
      consecutive_failures: 12,
      last_success_at: fortyDaysAgo,
      terminal_failure_at: '2026-07-20T00:00:00Z',
      terminal_reason: 'auth-expiry',
    }),
  ]);
  render(<ContactSyncSettings />);

  await waitFor(() => expect(screen.getByText('Stale book')).toBeInTheDocument());
  expect(screen.getByText('Sync stopped — action needed')).toBeInTheDocument();
  expect(screen.getByText(/password or token was rejected/i)).toBeInTheDocument();
  expect(screen.getByText(/Last successful sync 40 days ago/)).toBeInTheDocument();
  // The generic "Sync failed" chip is suppressed while terminal.
  expect(screen.queryByText('Sync failed')).not.toBeInTheDocument();
});

test('terminal notice shows a recent success as a date rather than "0 days ago"', async () => {
  const oneHourAgo = new Date(Date.now() - 3_600_000).toISOString();
  vi.mocked(getContactSubscriptions).mockResolvedValue([
    sub({
      name: 'Just synced',
      last_success_at: oneHourAgo,
      terminal_failure_at: '2026-07-20T00:00:00Z',
      terminal_reason: 'remote-resource-deleted',
    }),
  ]);
  render(<ContactSyncSettings />);

  await waitFor(() => expect(screen.getByText('Just synced')).toBeInTheDocument());
  expect(
    screen.getByText(`Last successful sync ${formatLocalDate(oneHourAgo)}`),
  ).toBeInTheDocument();
});

// Issue #3451: a server that moved the address book with a 301/302/303 stops
// the sync with a reason that names the new address.
test('a redirected terminal subscription names the address the server moved it to', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([
    sub({
      name: 'Moved book',
      terminal_failure_at: '2026-07-20T00:00:00Z',
      terminal_reason: 'redirected',
      terminal_reason_params: { url: 'https://dav.example.com/new/' },
    }),
  ]);
  render(<ContactSyncSettings />);

  await waitFor(() => expect(screen.getByText('Moved book')).toBeInTheDocument());
  expect(
    screen.getByText(
      'The server moved this address book or calendar to https://dav.example.com/new/. Edit this subscription and change its URL to that address.',
    ),
  ).toBeInTheDocument();
});

// Issue #2917: a network failure must not surface the browser's raw
// "Failed to fetch"; the shared getErrorMessage() names the condition.
const NETWORK_ERROR = "Couldn't reach the server. Check your connection and try again.";

function expectNetworkError() {
  return waitFor(() => expect(screen.getByText(NETWORK_ERROR)).toBeInTheDocument());
}

function expectNoRawFetchMessage() {
  expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
}

test('a load network failure shows the localized network message', async () => {
  vi.mocked(getContactSubscriptions).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactSyncSettings />);

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a save network failure shows the localized network message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  vi.mocked(createContactSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Family' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://dav.example.com/ab/family/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a delete network failure shows the localized network message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 3, name: 'To Delete' })]);
  vi.mocked(deleteContactSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Delete To Delete' }));
  fireEvent.click(screen.getByRole('button', { name: /^delete$/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a sync network failure shows the localized network message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 2, name: 'Broken' })]);
  vi.mocked(syncContactSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

// Issue #2917: each catch site keeps its localized fallback for a non-Error
// throwable, so both arms of `err instanceof Error ? ... : t(...)` are covered.
test('a non-Error load rejection still shows the localized fallback message', async () => {
  vi.mocked(getContactSubscriptions).mockRejectedValue('offline');

  render(<ContactSyncSettings />);

  await waitFor(() =>
    expect(screen.getByText('Failed to load contact subscriptions.')).toBeInTheDocument(),
  );
});

test('a non-Error save rejection still shows the localized fallback message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  vi.mocked(createContactSubscription).mockRejectedValue('offline');

  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Family' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://dav.example.com/ab/family/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(screen.getByText('Failed to save the contact subscription.')).toBeInTheDocument(),
  );
});

test('a non-Error delete rejection still shows the localized fallback message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 3, name: 'To Delete' })]);
  vi.mocked(deleteContactSubscription).mockRejectedValue('offline');

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Delete To Delete' }));
  fireEvent.click(screen.getByRole('button', { name: /^delete$/i }));

  await waitFor(() =>
    expect(screen.getByText('Failed to delete the contact subscription.')).toBeInTheDocument(),
  );
});

test('a non-Error sync rejection still shows the localized fallback message', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 2, name: 'Broken' })]);
  vi.mocked(syncContactSubscription).mockRejectedValue('offline');

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await waitFor(() =>
    expect(
      screen.getByText('Contact sync failed. Please check the URL and credentials.'),
    ).toBeInTheDocument(),
  );
});

test('a never-succeeded terminal subscription says so', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([
    sub({
      name: 'New book',
      last_success_at: null,
      terminal_failure_at: '2026-07-20T00:00:00Z',
      terminal_reason: 'remote-resource-deleted',
    }),
  ]);
  render(<ContactSyncSettings />);

  await waitFor(() => expect(screen.getByText('New book')).toBeInTheDocument());
  expect(screen.getByText('This subscription has never synced successfully.')).toBeInTheDocument();
});

// Issue #1779 / #3891: a failed list load must not claim nothing is connected.
test('a failed load shows the shared load error, no empty state, and retries', async () => {
  vi.mocked(getContactSubscriptions).mockRejectedValueOnce(new Error('boom'));
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ name: 'Recovered' })]);
  render(<ContactSyncSettings />);

  expect(await screen.findByRole('alert')).toHaveTextContent(/couldn.t load this data/i);
  expect(screen.queryByText('No address books connected yet.')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('Recovered')).toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

// Issue #4122: save errors in the add/edit dialog must render inside the open
// modal, not only on the page-level alert hidden behind it.
test('an add save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  vi.mocked(createContactSubscription).mockRejectedValue(
    new UserFacingError('contact save exploded'),
  );

  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Broken' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://dav.example.com/ab/broken/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('contact save exploded');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect((screen.getByLabelText('Name *') as HTMLInputElement).value).toBe('Broken');
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('an edit save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 7, name: 'Personal' })]);
  vi.mocked(updateContactSubscription).mockRejectedValue(
    new UserFacingError('contact update failed'),
  );

  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Personal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /edit/i }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('contact update failed');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('the dialog save error is cleared when closing, reopening, and saving again (#4122)', async () => {
  const secondSave = deferred<ContactSubscription>();
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  vi.mocked(createContactSubscription)
    .mockRejectedValueOnce(new UserFacingError('first failure'))
    .mockReturnValueOnce(secondSave.promise);

  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Broken' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://dav.example.com/ab/broken/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  let dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('first failure');

  fireEvent.click(within(dialog).getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument());

  // The dialog stays open until the save settles (#4439).
  await act(async () => secondSave.reject(new UserFacingError('second failure')));
  expect(within(dialog).getByRole('alert')).toHaveTextContent('second failure');

  fireEvent.click(within(dialog).getByRole('button', { name: /cancel/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  dialog = screen.getByRole('dialog');
  expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument();
});

// Issue #4439: a save in flight owns the dialog. Closing it then would hide
// the inline error and throw away what the user typed.
async function startAdd() {
  vi.mocked(getContactSubscriptions).mockResolvedValue([]);
  render(<ContactSyncSettings />);
  await waitFor(() =>
    expect(screen.getByText('No address books connected yet.')).toBeInTheDocument(),
  );
  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Typed name' } });
  fireEvent.change(screen.getByLabelText(/address book url/i), {
    target: { value: 'https://example.com/x/' },
  });
}

function clickSave() {
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
}

test.each(DISMISSALS)(
  '%s cannot close the add dialog while saving, and a failure shows inline (#4439)',
  async (how) => {
    const save = deferred<ContactSubscription>();
    vi.mocked(createContactSubscription).mockReturnValue(save.promise);
    await startAdd();
    clickSave();
    expect(createContactSubscription).toHaveBeenCalledTimes(1);

    attemptDismiss(how);
    expect(screen.queryByRole('dialog')).toBeInTheDocument();

    await act(async () => save.reject(new UserFacingError('server said no')));
    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByRole('alert')).toHaveTextContent('server said no');
    expect(within(dialog).getByLabelText('Name *')).toHaveValue('Typed name');
    expect(within(dialog).getByLabelText(/address book url/i)).toHaveValue(
      'https://example.com/x/',
    );
  },
);

test('Cancel is disabled only while saving, and works again after a failure (#4439)', async () => {
  const save = deferred<ContactSubscription>();
  vi.mocked(createContactSubscription).mockReturnValue(save.promise);
  await startAdd();
  const cancel = screen.getByRole('button', { name: 'Cancel' });
  expect(cancel).toBeEnabled();
  clickSave();
  expect(cancel).toBeDisabled();

  await act(async () => save.reject(new UserFacingError('server said no')));
  expect(cancel).toBeEnabled();
  attemptDismiss('Cancel');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

test('Escape cannot close the edit dialog while saving; success closes it (#4439)', async () => {
  const save = deferred<ContactSubscription>();
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub({ id: 7, name: 'Original' })]);
  vi.mocked(updateContactSubscription).mockReturnValue(save.promise);
  render(<ContactSyncSettings />);
  await waitFor(() => expect(screen.getByText('Original')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  clickSave();

  attemptDismiss('Escape');
  expect(screen.queryByRole('dialog')).toBeInTheDocument();

  await act(async () => save.resolve(sub({ id: 7, name: 'Renamed' })));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.getByText('Renamed')).toBeInTheDocument();
});

test('Escape still closes the dialog when nothing is saving (#4439)', async () => {
  await startAdd();
  attemptDismiss('Escape');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

// The first sync runs after the save has succeeded, so it must not lock a
// dialog the user opens meanwhile.
test('a dialog opened during the first sync can still be cancelled (#4439)', async () => {
  vi.mocked(createContactSubscription).mockResolvedValue(sub({ id: 5, name: 'Typed name' }));
  vi.mocked(syncContactSubscription).mockReturnValue(new Promise(() => {}));
  await startAdd();
  clickSave();
  await waitFor(() => expect(syncContactSubscription).toHaveBeenCalledWith(5));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add address book/i }));
  attemptDismiss('Cancel');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

test('a failed sync returns focus to its button', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub()]);
  const request = deferred<never>();
  vi.mocked(syncContactSubscription).mockReturnValue(request.promise);
  render(<ContactSyncSettings />);
  const button = await screen.findByRole('button', { name: 'Sync now' });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});

test('a failed delete returns focus to the confirm button', async () => {
  vi.mocked(getContactSubscriptions).mockResolvedValue([sub()]);
  const request = deferred<never>();
  vi.mocked(deleteContactSubscription).mockReturnValue(request.promise);
  render(<ContactSyncSettings />);
  fireEvent.click(await screen.findByRole('button', { name: /^Delete / }));
  const confirm = within(await screen.findByRole('dialog')).getByRole('button', {
    name: 'Delete',
  });

  await pressAndLoseFocus(confirm);
  request.reject(new Error('nope'));

  await waitFor(() => expect(confirm).toHaveFocus());
});
