import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import {
  type CalendarSubscription,
  createCalendarSubscription,
  deleteCalendarSubscription,
  getCalendarSubscriptions,
  syncCalendarSubscription,
  updateCalendarSubscription,
} from '../api/calendars';
import { attemptDismiss, DISMISSALS, deferred } from '../testSupport/dialogDismiss';
import { formatLocalDate } from '../timeFormat';
import { UserFacingError } from '../utils/userFacingError';
import CalendarSyncSettings from './CalendarSyncSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

vi.mock('../api/calendars', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/calendars')>();
  return {
    ...actual,
    getCalendarSubscriptions: vi.fn(),
    createCalendarSubscription: vi.fn(),
    updateCalendarSubscription: vi.fn(),
    deleteCalendarSubscription: vi.fn(),
    syncCalendarSubscription: vi.fn(),
  };
});

function calendar(overrides: Partial<CalendarSubscription> = {}): CalendarSubscription {
  return {
    id: 1,
    name: 'Personal',
    url: 'https://cloud.example.com/dav/calendars/user/personal/',
    username: '',
    has_password: false,
    sync_enabled: true,
    past_days: 5,
    future_days: 10,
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
    ...overrides,
  };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-07-15T12:00:00Z'));
  vi.mocked(getCalendarSubscriptions).mockReset();
  vi.mocked(createCalendarSubscription).mockReset();
  vi.mocked(updateCalendarSubscription).mockReset();
  vi.mocked(deleteCalendarSubscription).mockReset();
  vi.mocked(syncCalendarSubscription).mockReset();
});

test('shows the empty state when no calendars are connected', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());
});

test('lists an existing calendar with its sync status', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({ name: 'Work', last_sync_status: 'error', last_sync_error: 'auth failed' }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Work')).toBeInTheDocument());
  expect(screen.getByText('Sync failed')).toBeInTheDocument();
});

test('adding a calendar creates it and triggers an immediate sync', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  const created = calendar({ id: 5, name: 'New Calendar', url: 'https://example.com/cal/' });
  vi.mocked(createCalendarSubscription).mockResolvedValue(created);
  vi.mocked(syncCalendarSubscription).mockResolvedValue({
    message: 'ok',
    created: 3,
    updated: 0,
    skipped: 0,
  });

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Calendar' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/cal/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createCalendarSubscription).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'New Calendar', url: 'https://example.com/cal/' }),
    ),
  );
  await waitFor(() => expect(syncCalendarSubscription).toHaveBeenCalledWith(5));
  await waitFor(() => expect(screen.getByText(/sync complete: 3 created/i)).toBeInTheDocument());
});

test('editing a calendar prefills the form and saves via update', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 7, name: 'Personal' })]);
  vi.mocked(updateCalendarSubscription).mockResolvedValue(calendar({ id: 7, name: 'Renamed' }));

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Personal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /edit/i }));
  const nameInput = screen.getByLabelText('Name *') as HTMLInputElement;
  expect(nameInput.value).toBe('Personal');

  fireEvent.change(nameInput, { target: { value: 'Renamed' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateCalendarSubscription).toHaveBeenCalledWith(
      7,
      expect.objectContaining({ name: 'Renamed' }),
    ),
  );
});

test('deleting a calendar asks for confirmation before removing it', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 3, name: 'To Delete' })]);
  vi.mocked(deleteCalendarSubscription).mockResolvedValue(undefined);

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Delete To Delete' }));
  expect(screen.getByText('Delete calendar?')).toBeInTheDocument();
  expect(deleteCalendarSubscription).not.toHaveBeenCalled();

  // The confirm dialog's own Delete button (there are now two "Delete" buttons on screen).
  fireEvent.click(screen.getAllByRole('button', { name: /^delete$/i })[0]);

  await waitFor(() => expect(deleteCalendarSubscription).toHaveBeenCalledWith(3));
  await waitFor(() => expect(screen.queryByText('To Delete')).not.toBeInTheDocument());
});

test('manual sync reports the result and reloads the list', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({ id: 9, name: 'Manual Sync Cal' }),
  ]);
  vi.mocked(syncCalendarSubscription).mockResolvedValue({
    message: 'ok',
    created: 0,
    updated: 2,
    skipped: 1,
  });

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Manual Sync Cal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await waitFor(() => expect(syncCalendarSubscription).toHaveBeenCalledWith(9));
  await waitFor(() =>
    expect(screen.getByText(/sync complete: 0 created, 2 updated/i)).toBeInTheDocument(),
  );
});

test('a sync failure surfaces the error instead of throwing', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 2, name: 'Broken Cal' })]);
  vi.mocked(syncCalendarSubscription).mockRejectedValue(
    new UserFacingError('calendar unreachable'),
  );

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken Cal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await waitFor(() => expect(screen.getByText('calendar unreachable')).toBeInTheDocument());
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
  vi.mocked(getCalendarSubscriptions).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<CalendarSyncSettings />);

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a save network failure shows the localized network message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  vi.mocked(createCalendarSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Calendar' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/cal/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a delete network failure shows the localized network message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 3, name: 'To Delete' })]);
  vi.mocked(deleteCalendarSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Delete To Delete' }));
  fireEvent.click(screen.getByRole('button', { name: /^delete$/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a sync network failure shows the localized network message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 2, name: 'Broken Cal' })]);
  vi.mocked(syncCalendarSubscription).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken Cal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

// Issue #2917: each catch site keeps its localized fallback for a non-Error
// throwable, so both arms of `err instanceof Error ? ... : t(...)` are covered.
test('a non-Error load rejection still shows the localized fallback message', async () => {
  vi.mocked(getCalendarSubscriptions).mockRejectedValue('offline');

  render(<CalendarSyncSettings />);

  await waitFor(() =>
    expect(screen.getByText('Failed to load calendar subscriptions.')).toBeInTheDocument(),
  );
});

test('a non-Error save rejection still shows the localized fallback message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  vi.mocked(createCalendarSubscription).mockRejectedValue('offline');

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Calendar' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/cal/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(screen.getByText('Failed to save the calendar subscription.')).toBeInTheDocument(),
  );
});

test('a non-Error delete rejection still shows the localized fallback message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 3, name: 'To Delete' })]);
  vi.mocked(deleteCalendarSubscription).mockRejectedValue('offline');

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Delete To Delete' }));
  fireEvent.click(screen.getByRole('button', { name: /^delete$/i }));

  await waitFor(() =>
    expect(screen.getByText('Failed to delete the calendar subscription.')).toBeInTheDocument(),
  );
});

test('a non-Error sync rejection still shows the localized fallback message', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 2, name: 'Broken Cal' })]);
  vi.mocked(syncCalendarSubscription).mockRejectedValue('offline');

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Broken Cal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /sync now/i }));

  await waitFor(() =>
    expect(
      screen.getByText('Calendar sync failed. Please check the URL and credentials.'),
    ).toBeInTheDocument(),
  );
});

test('shows a standing-failure health line with the incident start and consecutive count', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({
      name: 'Flaky',
      last_sync_status: 'error',
      last_sync_error: 'auth failed',
      consecutive_failures: 9,
      incident_first_failure_at: '2026-08-27T14:03:00Z',
      last_success_at: '2026-08-26T17:04:00Z',
    }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Flaky')).toBeInTheDocument());
  // Chip switches to the counted form past the first failure.
  expect(screen.getByText('Sync failed ×9')).toBeInTheDocument();
  expect(screen.getByText(/9 consecutive failures/)).toBeInTheDocument();
  expect(screen.getByText(/last success/)).toBeInTheDocument();
});

test('shows the last run tallies for a healthy subscription', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({
      name: 'Healthy',
      last_sync_status: 'success',
      last_synced_at: '2026-08-27T09:00:00Z',
      last_run_stats: { created: 1, updated: 2, skipped: 3 },
    }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Healthy')).toBeInTheDocument());
  expect(screen.getByText(/1 created, 2 updated, 3 skipped/)).toBeInTheDocument();
  expect(screen.queryByText(/consecutive failures/)).not.toBeInTheDocument();
});

test('warns when an http:// URL is paired with credentials', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'http://example.com/cal/' },
  });

  expect(screen.queryByText(/unencrypted http/i)).not.toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'alice' } });

  expect(screen.getByText(/unencrypted http/i)).toBeInTheDocument();
});

test('surfaces a terminal-failure notice with an actionable message (INT-04)', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({
      name: 'Broken',
      last_sync_status: 'error',
      consecutive_failures: 9,
      last_success_at: null,
      terminal_failure_at: '2026-07-01T00:00:00Z',
      terminal_reason: 'auth-expiry',
    }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Broken')).toBeInTheDocument());
  expect(screen.getByText('Sync stopped — action needed')).toBeInTheDocument();
  expect(screen.getByText(/password or token was rejected/i)).toBeInTheDocument();
  expect(screen.getByText('This subscription has never synced successfully.')).toBeInTheDocument();
  // The generic "failing since" line is replaced by the terminal notice.
  expect(screen.queryByText(/consecutive failures/)).not.toBeInTheDocument();
});

test('terminal notice shows a staleness age when a past success exists', async () => {
  const fortyDaysAgo = new Date(Date.now() - 40 * 86_400_000).toISOString();
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({
      name: 'Stale',
      last_success_at: fortyDaysAgo,
      terminal_failure_at: '2026-07-01T00:00:00Z',
      terminal_reason: 'remote-resource-deleted',
    }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Stale')).toBeInTheDocument());
  expect(screen.getByText(/no longer exists/i)).toBeInTheDocument();
  expect(screen.getByText(/Last successful sync 40 days ago/)).toBeInTheDocument();
});

test('terminal notice shows a recent success as a date rather than "0 days ago"', async () => {
  const oneHourAgo = new Date(Date.now() - 3_600_000).toISOString();
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([
    calendar({
      name: 'Just synced',
      last_success_at: oneHourAgo,
      terminal_failure_at: '2026-07-01T00:00:00Z',
      terminal_reason: 'remote-resource-deleted',
    }),
  ]);
  render(<CalendarSyncSettings />);

  await waitFor(() => expect(screen.getByText('Just synced')).toBeInTheDocument());
  expect(
    screen.getByText(`Last successful sync ${formatLocalDate(oneHourAgo)}`),
  ).toBeInTheDocument();
});

// Issue #4122: save errors in the add/edit dialog must render inside the open
// modal, not only on the page-level alert hidden behind it.
test('an add save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  vi.mocked(createCalendarSubscription).mockRejectedValue(
    new UserFacingError('calendar save exploded'),
  );

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Broken' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/cal/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('calendar save exploded');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect((screen.getByLabelText('Name *') as HTMLInputElement).value).toBe('Broken');
  // The page-level alert stays empty; the dialog's alert is the only one.
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('an edit save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 7, name: 'Personal' })]);
  vi.mocked(updateCalendarSubscription).mockRejectedValue(
    new UserFacingError('calendar update failed'),
  );

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Personal')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /edit/i }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('calendar update failed');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('the dialog save error is cleared when closing, reopening, and saving again (#4122)', async () => {
  const secondSave = deferred<CalendarSubscription>();
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  vi.mocked(createCalendarSubscription)
    .mockRejectedValueOnce(new UserFacingError('first failure'))
    .mockReturnValueOnce(secondSave.promise);

  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Broken' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/cal/' },
  });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  let dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('first failure');

  // Clicking Save again clears the old error immediately.
  fireEvent.click(within(dialog).getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument());

  // The dialog stays open until the save settles (#4439).
  await act(async () => secondSave.reject(new UserFacingError('second failure')));
  expect(within(dialog).getByRole('alert')).toHaveTextContent('second failure');

  // Closing and reopening starts from a clean dialog too.
  fireEvent.click(within(dialog).getByRole('button', { name: /cancel/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  dialog = screen.getByRole('dialog');
  expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument();
});

// Issue #4439: a save in flight owns the dialog. Closing it then would hide
// the inline error and throw away what the user typed.
async function startAdd() {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([]);
  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('No calendars connected yet.')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Typed name' } });
  fireEvent.change(screen.getByLabelText(/calendar url/i), {
    target: { value: 'https://example.com/x/' },
  });
}

function clickSave() {
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
}

test.each(DISMISSALS)(
  '%s cannot close the add dialog while saving, and a failure shows inline (#4439)',
  async (how) => {
    const save = deferred<CalendarSubscription>();
    vi.mocked(createCalendarSubscription).mockReturnValue(save.promise);
    await startAdd();
    clickSave();
    expect(createCalendarSubscription).toHaveBeenCalledTimes(1);

    attemptDismiss(how);
    expect(screen.queryByRole('dialog')).toBeInTheDocument();

    await act(async () => save.reject(new UserFacingError('server said no')));
    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByRole('alert')).toHaveTextContent('server said no');
    expect(within(dialog).getByLabelText('Name *')).toHaveValue('Typed name');
    expect(within(dialog).getByLabelText(/calendar url/i)).toHaveValue('https://example.com/x/');
  },
);

test('Cancel is disabled only while saving, and works again after a failure (#4439)', async () => {
  const save = deferred<CalendarSubscription>();
  vi.mocked(createCalendarSubscription).mockReturnValue(save.promise);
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
  const save = deferred<CalendarSubscription>();
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar({ id: 7, name: 'Original' })]);
  vi.mocked(updateCalendarSubscription).mockReturnValue(save.promise);
  render(<CalendarSyncSettings />);
  await waitFor(() => expect(screen.getByText('Original')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  clickSave();

  attemptDismiss('Escape');
  expect(screen.queryByRole('dialog')).toBeInTheDocument();

  await act(async () => save.resolve(calendar({ id: 7, name: 'Renamed' })));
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
  vi.mocked(createCalendarSubscription).mockResolvedValue(calendar({ id: 5, name: 'Typed name' }));
  vi.mocked(syncCalendarSubscription).mockReturnValue(new Promise(() => {}));
  await startAdd();
  clickSave();
  await waitFor(() => expect(syncCalendarSubscription).toHaveBeenCalledWith(5));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add calendar/i }));
  attemptDismiss('Cancel');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

test('a failed sync returns focus to its button', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar()]);
  const request = deferred<never>();
  vi.mocked(syncCalendarSubscription).mockReturnValue(request.promise);
  render(<CalendarSyncSettings />);
  const button = await screen.findByRole('button', { name: 'Sync now' });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});

test('a failed delete returns focus to the confirm button', async () => {
  vi.mocked(getCalendarSubscriptions).mockResolvedValue([calendar()]);
  const request = deferred<never>();
  vi.mocked(deleteCalendarSubscription).mockReturnValue(request.promise);
  render(<CalendarSyncSettings />);
  fireEvent.click(await screen.findByRole('button', { name: /^Delete / }));
  const confirm = within(await screen.findByRole('dialog')).getByRole('button', {
    name: 'Delete',
  });

  await pressAndLoseFocus(confirm);
  request.reject(new Error('nope'));

  await waitFor(() => expect(confirm).toHaveFocus());
});
