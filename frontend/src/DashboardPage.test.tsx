import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { createActivity } from './api/activities';
import { listCircles } from './api/circles';
import { ApiError } from './api/client';
import { dismissContactSyncConflict, restoreContactSyncConflict } from './api/contactSyncConflicts';
import {
  type Contact,
  type ContactRecordResponse,
  type ContactsResponse,
  getContactRecord,
  getContacts,
} from './api/contacts';
import { type DashboardResponse, getDashboard } from './api/dashboard';
import { getUpcomingOccasions, type UpcomingOccasion } from './api/occasionObligations';
import { completeReminder, skipReminder } from './api/reminders';
import { SnackbarProvider } from './context/SnackbarContext';
import DashboardPage from './DashboardPage';
import { DateFormatProvider } from './DateFormatProvider';
import i18n from './i18n/config';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import { makeActivity } from './testSupport/factories';
import { localISODate } from './utils/localDate';
import { UserFacingError } from './utils/userFacingError';

// M3: the page
// now fetches one GET /dashboard composite instead of fanning out to four
// endpoints plus a per-reminder contact lookup. This codebase's vitest has
// no auto-cleanup (CLAUDE.md frontend trap #1).
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.clearAllMocks();
});

vi.mock('./api/dashboard', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/dashboard')>();
  return { ...actual, getDashboard: vi.fn() };
});
vi.mock('./api/reminders', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/reminders')>();
  return {
    ...actual,
    completeReminder: vi.fn(),
    skipReminder: vi.fn(),
  };
});
vi.mock('./api/activities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/activities')>();
  return { ...actual, createActivity: vi.fn() };
});
vi.mock('./api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contacts')>();
  return { ...actual, getContacts: vi.fn(), getContactRecord: vi.fn() };
});
vi.mock('./api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/circles')>();
  return { ...actual, listCircles: vi.fn() };
});
vi.mock('./api/contactSyncConflicts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contactSyncConflicts')>();
  return { ...actual, restoreContactSyncConflict: vi.fn(), dismissContactSyncConflict: vi.fn() };
});
vi.mock('./api/occasionObligations', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/occasionObligations')>();
  return { ...actual, getUpcomingOccasions: vi.fn() };
});

function contactsPage(contacts: Contact[]): ContactsResponse {
  return { contacts, next_cursor: '', limit: 100 };
}

function contactRecord(id: number, firstname: string, lastname: string): ContactRecordResponse {
  return {
    id,
    uid: `uid-${id}`,
    etag: 'etag-1',
    revision: 1,
    card: {
      name: {
        components: [
          { kind: 'given', value: firstname },
          { kind: 'surname', value: lastname },
        ],
      },
    },
    crm: {},
  };
}

const getDashboardMock = vi.mocked(getDashboard);
const completeReminderMock = vi.mocked(completeReminder);
const skipReminderMock = vi.mocked(skipReminder);
const listCirclesMock = vi.mocked(listCircles);
const restoreSyncConflictMock = vi.mocked(restoreContactSyncConflict);
const dismissSyncConflictMock = vi.mocked(dismissContactSyncConflict);
const getUpcomingOccasionsMock = vi.mocked(getUpcomingOccasions);

function emptyDashboard(): DashboardResponse {
  return {
    birthdays: [],
    random_contacts: [],
    upcoming_reminders: [],
    overdue: [],
    favorites: [],
    reach_out_suggestions: [],
    contact_sync_conflicts: [],
    data_decay_overdue: [],
    birthdays_total: 0,
    upcoming_reminders_total: 0,
    overdue_total: 0,
    reach_out_suggestions_total: 0,
    contact_sync_conflicts_total: 0,
    data_decay_overdue_total: 0,
    contacts_total: 0,
    favorites_total: 0,
    reminders_due_week_total: 0,
  };
}

function dashboardReminder(id: number, message: string, contactName = `Contact ${id}`) {
  return {
    ID: id,
    message,
    by_mail: false,
    remind_at: '2026-08-12T00:00:00Z',
    recurrence: 'once' as const,
    reoccur_from_completion: true,
    completed: false,
    email_sent: false,
    contact_id: 3,
    contact_name: contactName,
  };
}

beforeEach(() => {
  vi.mocked(getContacts).mockResolvedValue(contactsPage([]));
  vi.mocked(getContactRecord).mockReset();
  vi.mocked(getContactRecord).mockResolvedValue(contactRecord(4, 'Fay', 'Vorite'));
  getDashboardMock.mockReset();
  completeReminderMock.mockReset();
  skipReminderMock.mockReset();
  listCirclesMock.mockReset();
  restoreSyncConflictMock.mockReset();
  dismissSyncConflictMock.mockReset();
  getUpcomingOccasionsMock.mockReset();
  getUpcomingOccasionsMock.mockResolvedValue({ occasions: [], days: 30 });
  listCirclesMock.mockResolvedValue({
    circles: [],
    total: 0,
    next_cursor: '',
    limit: 200,
    members: [],
  });
});

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/dashboard']}>
      <DateFormatProvider>
        <SnackbarProvider>
          <Routes>
            <Route path="/dashboard" element={<DashboardPage />} />
            <Route path="/contacts/:id" element={<div>CONTACT DETAIL PAGE</div>} />
            <Route path="/entities/:id" element={<div>ENTITY DETAIL PAGE</div>} />
          </Routes>
        </SnackbarProvider>
      </DateFormatProvider>
    </MemoryRouter>,
  );
}

test('a failed dashboard fetch shows the error with a Try again that reloads it (issue #1478)', async () => {
  silenceAppConsoleErrors();
  getDashboardMock.mockRejectedValueOnce(new UserFacingError('Service unavailable'));
  getDashboardMock.mockResolvedValueOnce(emptyDashboard());

  renderPage();

  expect(await screen.findByText('Service unavailable')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Try again' }));

  await waitFor(() => expect(screen.queryByText('Service unavailable')).not.toBeInTheDocument());
  expect(getDashboardMock).toHaveBeenCalledTimes(2);
  expect(screen.getByRole('heading', { name: 'Dashboard' })).toBeInTheDocument();
});

test('fetches the dashboard composite once and renders all four blocks', async () => {
  getDashboardMock.mockResolvedValue({
    birthdays: [{ type: 'contact', name: 'Bea Birthday', birthday: '--08-20', contact_id: 1 }],
    random_contacts: [{ ID: 2, firstname: 'Randy', lastname: 'Contact', archived: false }],
    favorites: [{ ID: 4, firstname: 'Fay', lastname: 'Vorite', is_favorite: true }],
    upcoming_reminders: [
      {
        ID: 9,
        message: 'Call Nicky',
        by_mail: false,
        remind_at: '2026-08-12T00:00:00Z',
        recurrence: 'once',
        reoccur_from_completion: true,
        completed: false,
        email_sent: false,
        contact_id: 3,
        contact_name: 'Nicky Name',
      },
    ],
    overdue: [],
    reach_out_suggestions: [],
    contact_sync_conflicts: [],
    data_decay_overdue: [],
    birthdays_total: 1,
    upcoming_reminders_total: 1,
    overdue_total: 0,
    reach_out_suggestions_total: 0,
    contact_sync_conflicts_total: 0,
    data_decay_overdue_total: 0,
    contacts_total: 0,
    favorites_total: 0,
    reminders_due_week_total: 0,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Bea Birthday')).toBeInTheDocument());
  expect(screen.getByText('Randy Contact')).toBeInTheDocument();
  // Issue #173: the favorites block renders its contacts.
  expect(screen.getByText('Fay Vorite')).toBeInTheDocument();
  // #196: the decorative avatar initial must not double into a card link's
  // accessible name ("FFay Vorite") -- favorites, birthdays and stay-in-touch
  // all wrap an <Avatar> inside `component={Link}`.
  expect(screen.getByRole('link', { name: 'Fay Vorite' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /^Bea Birthday/ })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /^Randy Contact/ })).toBeInTheDocument();
  expect(screen.getByText('Call Nicky')).toBeInTheDocument();
  // The reminder's contact_name is embedded server-side (M3 design decision
  // 2) -- no separate per-reminder contact fetch happens.
  expect(screen.getByText('Nicky Name')).toBeInTheDocument();
  // #2536: every user-supplied name on the dashboard carries the marker the
  // pseudo-locale e2e scan uses to tell data from hardcoded copy. The birthday
  // name also carries it on its `title` attribute.
  for (const name of ['Bea Birthday', 'Randy Contact', 'Fay Vorite', 'Nicky Name', 'Call Nicky']) {
    expect(screen.getByText(name)).toHaveAttribute('data-user-content');
  }
  expect(screen.getByText('Bea Birthday')).toHaveAttribute('title', 'Bea Birthday');
  expect(getDashboardMock).toHaveBeenCalledTimes(1);
});

// Issue #3809: a quick add-activity button on dashboard contact cards opens the
// dialog for that contact without navigating to the contact page.
test('the quick add-activity button on a favorite opens the dialog preselected', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    favorites: [{ ID: 4, firstname: 'Fay', lastname: 'Vorite', is_favorite: true }],
    random_contacts: [{ ID: 2, firstname: 'Randy', lastname: 'Contact', archived: false }],
  });
  vi.mocked(createActivity).mockResolvedValue(makeActivity({ ID: 9 }));
  renderPage();

  expect(
    await screen.findByRole('button', { name: 'Add activity for Randy Contact' }),
  ).toBeInTheDocument();
  fireEvent.click(await screen.findByRole('button', { name: 'Add activity for Fay Vorite' }));
  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByText('Fay Vorite')).toBeInTheDocument();
  expect(getContactRecord).toHaveBeenCalledWith(4);
  fireEvent.change(within(dialog).getByRole('textbox', { name: 'Title' }), {
    target: { value: 'Coffee' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(createActivity).toHaveBeenCalledWith(
      expect.objectContaining({ title: 'Coffee', contact_ids: [4] }),
    ),
  );
});

test('favorite and random contact cards show their circles and each opens quick-add', async () => {
  listCirclesMock.mockResolvedValue({
    circles: [
      {
        id: 'c1',
        name: 'Climbers',
        created_at: '2026-01-01T00:00:00Z',
        updated_at: '2026-01-01T00:00:00Z',
      },
    ],
    total: 1,
    next_cursor: '',
    limit: 200,
    members: [
      { id: 1, circle_id: 'c1', member_vcard_uid: 'uid-4' },
      { id: 2, circle_id: 'c1', member_vcard_uid: 'uid-2' },
    ],
  });
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    favorites: [{ ID: 4, uid: 'uid-4', firstname: 'Fay', lastname: 'Vorite', is_favorite: true }],
    random_contacts: [
      { ID: 2, uid: 'uid-2', firstname: 'Randy', lastname: 'Contact', archived: false },
    ],
  });
  renderPage();

  expect(await screen.findAllByText('Climbers')).toHaveLength(2);
  fireEvent.click(await screen.findByRole('button', { name: 'Add activity for Randy Contact' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();
});

async function openQuickAddDialogAndSave() {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    favorites: [{ ID: 4, firstname: 'Fay', lastname: 'Vorite', is_favorite: true }],
  });
  vi.mocked(getContactRecord).mockResolvedValue(contactRecord(4, 'Fay', 'Vorite'));
  renderPage();
  fireEvent.click(await screen.findByRole('button', { name: 'Add activity for Fay Vorite' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByRole('textbox', { name: 'Title' }), {
    target: { value: 'Coffee' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));
  return dialog;
}

test('saving from the quick-add dialog creates the activity for that contact and closes', async () => {
  vi.mocked(createActivity).mockResolvedValue(makeActivity({ ID: 9 }));
  await openQuickAddDialogAndSave();

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(createActivity).toHaveBeenCalledWith(
    expect.objectContaining({ title: 'Coffee', contact_ids: [4] }),
  );
});

test('a failed quick-add save keeps the dialog open with an error', async () => {
  silenceAppConsoleErrors();
  vi.mocked(createActivity).mockRejectedValue(new ApiError('boom', 'INTERNAL', 500));
  const dialog = await openQuickAddDialogAndSave();

  expect(await within(dialog).findByText('Failed to save activity')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
});

test('a refusal on end_date is surfaced on the dialog field, not as a generic failure', async () => {
  vi.mocked(createActivity).mockRejectedValue(
    new ApiError(
      'Invalid value for field end_date',
      'INVALID_INPUT',
      400,
      { field: 'end_date', reason: 'end date precedes the start date' },
      undefined,
      'activity_end_before_start',
    ),
  );
  const dialog = await openQuickAddDialogAndSave();

  expect(
    await within(dialog).findByText('The end date cannot be before the start date'),
  ).toBeInTheDocument();
});

// #3164: each empty card says what the block shows and where to act. The
// dashboard has no create action of its own, so the cards point at the
// contact page instead of adding buttons (the all-clear dashboard stays clean).
const NO_BIRTHDAYS =
  "No birthdays in the next two weeks. Birthdays come from your contacts — add one on a contact's page to see it here as it comes up.";
const NO_REMINDERS =
  "Nothing due right now. Reminders bring a follow-up back to you on the day you choose — set one from a contact's page.";
const NO_FAVORITES =
  'No favourites yet. Favourites keep the people you check in with most one click away — star someone in Contacts or on their page.';

test("empty dashboard renders each column's empty state without crashing", async () => {
  getDashboardMock.mockResolvedValue(emptyDashboard());

  renderPage();

  await waitFor(() => expect(screen.getByText(NO_BIRTHDAYS)).toBeInTheDocument());
  expect(screen.getByText(NO_REMINDERS)).toBeInTheDocument();
  // Issue #173: the favorites block's empty state.
  expect(screen.getByText(NO_FAVORITES)).toBeInTheDocument();
  // Text only: no button is added inside the empty cards.
  for (const text of [NO_BIRTHDAYS, NO_REMINDERS, NO_FAVORITES]) {
    const card = screen.getByText(text).closest('.MuiCard-root');
    expect(card).not.toBeNull();
    expect(within(card as HTMLElement).queryByRole('button')).toBeNull();
  }
});

test('completing a reminder refetches the dashboard and applies only reminder data', async () => {
  const refreshed = {
    ...emptyDashboard(),
    upcoming_reminders: [dashboardReminder(10, 'Call Someone Else', 'Refetched Name')],
    upcoming_reminders_total: 4,
    random_contacts: [{ ID: 5, firstname: 'New', lastname: 'Shuffle', archived: false }],
  };
  // Older servers may not send the summary counts; treat the missing due-week
  // count as zero, matching the initial dashboard load.
  delete (refreshed as Partial<DashboardResponse>).reminders_due_week_total;
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [dashboardReminder(9, 'Call Nicky', 'Nicky Name')],
      upcoming_reminders_total: 1,
      reminders_due_week_total: 1,
      random_contacts: [{ ID: 2, firstname: 'Randy', lastname: 'Contact', archived: false }],
    })
    .mockResolvedValueOnce(refreshed as DashboardResponse);
  completeReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('Call Nicky')).toBeInTheDocument();
  expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('1 reminder this week');
  fireEvent.click(screen.getByRole('button', { name: /^Complete\b/ }));

  await waitFor(() => expect(completeReminderMock).toHaveBeenCalledWith(9));
  expect(await screen.findByText('Call Someone Else')).toBeInTheDocument();
  expect(screen.getByText('Refetched Name')).toBeInTheDocument();
  expect(screen.getByText('Showing 1 of 4')).toBeInTheDocument();
  expect(getDashboardMock).toHaveBeenCalledTimes(2);
  expect(getDashboardMock).toHaveBeenLastCalledWith({ includePets: true });
  // The composite response's other sections must not replace what is on screen.
  expect(screen.getByText('Randy Contact')).toBeInTheDocument();
  expect(screen.queryByText('New Shuffle')).not.toBeInTheDocument();
  await waitFor(() => expect(screen.queryByTestId('dashboard-summary')).not.toBeInTheDocument());
});

test('skipping a due-this-week reminder uses the refetched due-week count and keeps suggested contacts', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [dashboardReminder(3, 'Follow up', 'Sam')],
      upcoming_reminders_total: 1,
      reminders_due_week_total: 2,
      random_contacts: [{ ID: 7, firstname: 'Stay', lastname: 'Put', archived: false }],
    })
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [],
      upcoming_reminders_total: 0,
      reminders_due_week_total: 1,
      random_contacts: [{ ID: 8, firstname: 'Reshuffled', lastname: 'Away', archived: false }],
    });
  skipReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('Follow up')).toBeInTheDocument();
  expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('2 reminders this week');
  expect(screen.getByText('Stay Put')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /^Skip\b/ }));

  await waitFor(() => expect(skipReminderMock).toHaveBeenCalledWith(3));
  await waitFor(() =>
    expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('1 reminder this week'),
  );
  expect(getDashboardMock).toHaveBeenCalledTimes(2);
  expect(getDashboardMock).toHaveBeenLastCalledWith({ includePets: true });
  expect(screen.getByText('Stay Put')).toBeInTheDocument();
  expect(screen.queryByText('Reshuffled Away')).not.toBeInTheDocument();
});

test('a failed reminder refetch still removes the completed reminder and shows the error', async () => {
  silenceAppConsoleErrors();
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [
        dashboardReminder(1, 'First reminder'),
        dashboardReminder(2, 'Keep this reminder'),
      ],
      upcoming_reminders_total: 2,
    })
    .mockRejectedValueOnce(new UserFacingError('Could not refresh reminders'));
  completeReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('First reminder')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[0]);

  await waitFor(() => expect(screen.queryByText('First reminder')).not.toBeInTheDocument());
  expect(screen.getByText('Keep this reminder')).toBeInTheDocument();
  expect(await screen.findByRole('alert')).toHaveTextContent('Could not refresh reminders');
});

test('a stale reminder refetch response does not overwrite the latest action', async () => {
  let resolveFirstRefresh!: (value: DashboardResponse) => void;
  let resolveSecondRefresh!: (value: DashboardResponse) => void;
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [
        dashboardReminder(1, 'First action'),
        dashboardReminder(2, 'Second action'),
      ],
      upcoming_reminders_total: 2,
      reminders_due_week_total: 2,
    })
    .mockImplementationOnce(
      () =>
        new Promise<DashboardResponse>((resolve) => {
          resolveFirstRefresh = resolve;
        }),
    )
    .mockImplementationOnce(
      () =>
        new Promise<DashboardResponse>((resolve) => {
          resolveSecondRefresh = resolve;
        }),
    );
  completeReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('First action')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[0]);
  await waitFor(() => expect(completeReminderMock).toHaveBeenCalledWith(1));
  await waitFor(() => expect(getDashboardMock).toHaveBeenCalledTimes(2));

  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[1]);
  await waitFor(() => expect(completeReminderMock).toHaveBeenCalledWith(2));
  await waitFor(() => expect(getDashboardMock).toHaveBeenCalledTimes(3));

  await act(async () => {
    resolveSecondRefresh({
      ...emptyDashboard(),
      upcoming_reminders: [dashboardReminder(3, 'Latest response')],
      upcoming_reminders_total: 1,
      reminders_due_week_total: 1,
    });
  });
  expect(await screen.findByText('Latest response')).toBeInTheDocument();

  await act(async () => {
    resolveFirstRefresh({
      ...emptyDashboard(),
      upcoming_reminders: [dashboardReminder(4, 'Stale response')],
      upcoming_reminders_total: 9,
      reminders_due_week_total: 7,
    });
  });
  expect(screen.getByText('Latest response')).toBeInTheDocument();
  expect(screen.queryByText('Stale response')).not.toBeInTheDocument();
  expect(screen.queryByText('Showing 1 of 9')).not.toBeInTheDocument();
  expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('1 reminder this week');
});

test('a stale reminder refetch failure is ignored', async () => {
  let rejectFirstRefresh!: (reason?: unknown) => void;
  let resolveSecondRefresh!: (value: DashboardResponse) => void;
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: [
        dashboardReminder(1, 'First action'),
        dashboardReminder(2, 'Second action'),
      ],
      upcoming_reminders_total: 2,
      reminders_due_week_total: 2,
    })
    .mockImplementationOnce(
      () =>
        new Promise<DashboardResponse>((_resolve, reject) => {
          rejectFirstRefresh = reject;
        }),
    )
    .mockImplementationOnce(
      () =>
        new Promise<DashboardResponse>((resolve) => {
          resolveSecondRefresh = resolve;
        }),
    );
  completeReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('First action')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[0]);
  await waitFor(() => expect(completeReminderMock).toHaveBeenCalledWith(1));
  await waitFor(() => expect(getDashboardMock).toHaveBeenCalledTimes(2));

  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[1]);
  await waitFor(() => expect(completeReminderMock).toHaveBeenCalledWith(2));
  await waitFor(() => expect(getDashboardMock).toHaveBeenCalledTimes(3));

  await act(async () => {
    resolveSecondRefresh({
      ...emptyDashboard(),
      upcoming_reminders: [dashboardReminder(3, 'Latest response')],
      upcoming_reminders_total: 1,
      reminders_due_week_total: 1,
    });
  });
  expect(await screen.findByText('Latest response')).toBeInTheDocument();

  await act(async () => {
    rejectFirstRefresh(new UserFacingError('Stale failure'));
  });
  expect(screen.getByText('Latest response')).toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('1 reminder this week');
});

test('an occasion reminder on the dashboard uses the localized title (#2915)', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    upcoming_reminders: [
      {
        ID: 7,
        message: 'Card for Cory: Cory Noaddr',
        occasion_obligation_id: 'ob-1',
        by_mail: false,
        remind_at: '2026-08-12T00:00:00Z',
        recurrence: 'once',
        reoccur_from_completion: false,
        completed: false,
        email_sent: false,
        contact_id: 3,
        contact_name: 'Cory Noaddr',
      },
    ],
    upcoming_reminders_total: 1,
  });

  renderPage();

  expect(await screen.findByText('Occasion — Card for Cory: Cory Noaddr')).toBeInTheDocument();
});

test('dashboard reminders split into Overdue and Upcoming groups with relative dates (#3253)', async () => {
  const day = (offset: number) => {
    const d = new Date();
    d.setDate(d.getDate() + offset);
    return `${localISODate(d)}T00:00:00Z`;
  };
  const base = {
    by_mail: false,
    recurrence: 'once' as const,
    reoccur_from_completion: false,
    completed: false,
    email_sent: false,
    contact_id: 3,
    contact_name: 'Nicky Name',
  };
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    upcoming_reminders: [
      { ...base, ID: 1, message: 'Late call', remind_at: day(-2) },
      { ...base, ID: 2, message: 'Later call', remind_at: day(21) },
    ],
    upcoming_reminders_total: 2,
  });

  renderPage();

  const overdue = await screen.findByRole('region', { name: 'Overdue' });
  const upcoming = screen.getByRole('region', { name: 'Upcoming' });
  expect(within(overdue).getByText('Late call')).toBeInTheDocument();
  expect(within(overdue).getByText('2 days ago')).toBeInTheDocument();
  expect(within(upcoming).getByText('Later call')).toBeInTheDocument();
  expect(within(upcoming).getByText('in 3 weeks')).toBeInTheDocument();
  // skip + complete stay inline on every row
  expect(within(overdue).getByRole('button', { name: /Skip/ })).toBeInTheDocument();
  expect(within(upcoming).getByRole('button', { name: /Complete/ })).toBeInTheDocument();
});

test('renders a CardDAV sync conflict and can restore or dismiss it (issue #395)', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    contact_sync_conflicts: [
      {
        id: 'conflict-1',
        created_at: '2026-08-24T00:00:00Z',
        updated_at: '2026-08-24T00:00:00Z',
        subscription_id: 5,
        contact_id: 42,
        field: 'phone',
        local_value: '[{"type":"work","value":"555-0100"}]',
        remote_value: '[]',
        status: 'pending',
        contact_vcard_uid: 'uid-42',
        contact_name: 'Grace Hopper',
        subscription_name: 'Work address book',
      },
    ],
  });
  restoreSyncConflictMock.mockResolvedValue();
  dismissSyncConflictMock.mockResolvedValue();
  vi.spyOn(window, 'confirm').mockReturnValue(true);

  renderPage();

  await waitFor(() => expect(screen.getByText('Grace Hopper')).toBeInTheDocument());
  // The conflict notice names the field and offers the local value back
  // (the caption renders "Phone: 555-0100 → —").
  expect(screen.getByText(/Phone: 555-0100/)).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /^Restore local value\b/ }));
  await waitFor(() => expect(restoreSyncConflictMock).toHaveBeenCalledWith('conflict-1'));
  await waitFor(() => expect(screen.queryByText('Grace Hopper')).not.toBeInTheDocument());
});

test('dismissing a sync conflict removes the notice', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    contact_sync_conflicts: [
      {
        id: 'conflict-2',
        created_at: '2026-08-24T00:00:00Z',
        updated_at: '2026-08-24T00:00:00Z',
        subscription_id: 5,
        contact_id: 43,
        field: 'job_title',
        local_value: 'Local Title',
        remote_value: 'Remote Title',
        status: 'pending',
        contact_vcard_uid: 'uid-43',
        contact_name: 'Ada Lovelace',
        subscription_name: 'Work address book',
      },
    ],
  });
  dismissSyncConflictMock.mockResolvedValue();

  renderPage();

  await waitFor(() => expect(screen.getByText('Ada Lovelace')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /^Dismiss\b/ }));
  await waitFor(() => expect(dismissSyncConflictMock).toHaveBeenCalledWith('conflict-2'));
  await waitFor(() => expect(screen.queryByText('Ada Lovelace')).not.toBeInTheDocument());
});

test('renders the upcoming occasions widget once the fetch succeeds', async () => {
  getDashboardMock.mockResolvedValue(emptyDashboard());
  const occasion: UpcomingOccasion = {
    contact_id: 9,
    contact_name: 'Freddie Mercury',
    source: 'birthday',
    label: 'Freddie Mercury',
    date: '2026-09-05',
    days_until: 3,
  };
  getUpcomingOccasionsMock.mockResolvedValue({ occasions: [occasion], days: 30 });

  renderPage();

  await waitFor(() => expect(getUpcomingOccasionsMock).toHaveBeenCalledWith({ days: 30 }));
  expect(await screen.findByText('Freddie Mercury')).toBeInTheDocument();
});

test('renders an overdue data decay policy and links to the contact (issue #352)', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    data_decay_overdue: [
      {
        policy: {
          id: 'decay-1',
          entity_id: 'uid-stale',
          interval_days: 365,
          active: true,
          created_at: '2025-01-01T00:00:00Z',
          updated_at: '2025-01-01T00:00:00Z',
        },
        health: { next_due: '2026-08-01T00:00:00Z', overdue_by: 40 },
        contact_id: 55,
        contact_name: 'Stale Sam',
      },
    ],
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Stale Sam')).toBeInTheDocument());
  expect(screen.getByText('40 days overdue')).toBeInTheDocument();
  const link = screen.getByRole('link', { name: /^Stale Sam/ });
  expect(link.getAttribute('href')).toBe('/contacts/55');
});

test('an all-clear data decay block is not rendered at all', async () => {
  getDashboardMock.mockResolvedValue(emptyDashboard());

  renderPage();

  // Wait for the loaded (not skeleton) state before asserting absence: the
  // block is absent both before and after load, so a call-count wait would
  // pass even if the page never rendered its data.
  await screen.findByText(NO_BIRTHDAYS);
  expect(screen.queryByText('Info Needs a Check')).not.toBeInTheDocument();
});

// Issue #1791: the server caps every list block and reports the uncapped size,
// so a truncated block says so (and an un-truncated one stays quiet).
test('shows "showing N of total" under a block the server truncated', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    birthdays: [{ type: 'contact', name: 'Bea Birthday', birthday: '--08-20', contact_id: 1 }],
    birthdays_total: 40,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Bea Birthday')).toBeInTheDocument());
  expect(screen.getByText('Showing 1 of 40')).toBeInTheDocument();
});

test('shows no truncation note when every row fits', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    birthdays: [{ type: 'contact', name: 'Bea Birthday', birthday: '--08-20', contact_id: 1 }],
    birthdays_total: 1,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Bea Birthday')).toBeInTheDocument());
  expect(screen.queryByText(/^Showing \d+ of \d+$/)).not.toBeInTheDocument();
});

// Issue #1791/#4146: the reminder refetch now re-reads the capped dashboard
// composite, so it keeps the 25-row cap, refreshes the total, fills contact
// names even for a row promoted from below the cap, and updates the summary.
test('a reminder refetch after completion keeps the block capped, names a promoted row, and updates due-week summary', async () => {
  const firstPage = Array.from({ length: 25 }, (_, i) =>
    dashboardReminder(i + 1, `Reminder ${i + 1}`, i === 0 ? 'Nicky Name' : `Contact ${i + 1}`),
  );
  // Reminder 26 was behind the cap, so its name was never loaded before.
  const secondPage = Array.from({ length: 25 }, (_, i) =>
    dashboardReminder(
      i + 2,
      `Reminder ${i + 2}`,
      i + 2 === 26 ? 'Twenty Six Contact' : `Contact ${i + 2}`,
    ),
  );
  getDashboardMock
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: firstPage,
      upcoming_reminders_total: 60,
      reminders_due_week_total: 1,
    })
    .mockResolvedValueOnce({
      ...emptyDashboard(),
      upcoming_reminders: secondPage,
      upcoming_reminders_total: 59,
      reminders_due_week_total: 0,
    });
  completeReminderMock.mockResolvedValue({ message: 'ok' });

  renderPage();

  expect(await screen.findByText('Showing 25 of 60')).toBeInTheDocument();
  expect(screen.getByTestId('dashboard-summary')).toHaveTextContent('1 reminder this week');
  fireEvent.click(screen.getAllByRole('button', { name: /^Complete\b/ })[0]);

  await waitFor(() => expect(screen.getByText('Showing 25 of 59')).toBeInTheDocument());
  expect(screen.getAllByRole('button', { name: /^Complete\b/ })).toHaveLength(25);
  expect(screen.queryByText('Reminder 27')).not.toBeInTheDocument();
  const promotedRow = screen.getByText('Reminder 26').closest('.MuiCard-root');
  expect(within(promotedRow as HTMLElement).getByText('Twenty Six Contact')).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByTestId('dashboard-summary')).not.toBeInTheDocument());
});

test('dismissing a sync conflict decrements its block total', async () => {
  const conflict = (id: string) => ({
    id,
    created_at: '2026-08-24T00:00:00Z',
    updated_at: '2026-08-24T00:00:00Z',
    subscription_id: 5,
    contact_id: 42,
    field: 'job_title' as const,
    local_value: 'Local Title',
    remote_value: 'Remote Title',
    status: 'pending' as const,
    contact_vcard_uid: `uid-${id}`,
    contact_name: `Conflict ${id}`,
    subscription_name: 'Work address book',
  });
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    contact_sync_conflicts: [conflict('c1'), conflict('c2')],
    contact_sync_conflicts_total: 30,
  });
  dismissSyncConflictMock.mockResolvedValue();

  renderPage();

  await waitFor(() => expect(screen.getByText('Showing 2 of 30')).toBeInTheDocument());
  fireEvent.click(screen.getAllByRole('button', { name: /^Dismiss\b/ })[0]);
  await waitFor(() => expect(screen.getByText('Showing 1 of 29')).toBeInTheDocument());
});

// Issue #1761: every Stay in Touch card explains why the contact is there,
// from the server's relationship day counts (the same cadence computation the
// cadence view uses).
test('Stay in Touch cards render a reason subtitle for each relationship shape', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    random_contacts: [
      {
        ID: 1,
        firstname: 'Overdue',
        lastname: 'Olive',
        relationship: { has_cadence: true, days_until_due: -5, days_since_last_interaction: 20 },
      },
      {
        ID: 2,
        firstname: 'Due',
        lastname: 'Dana',
        relationship: { has_cadence: true, days_until_due: 4, days_since_last_interaction: 10 },
      },
      {
        ID: 3,
        firstname: 'Today',
        lastname: 'Tara',
        relationship: { has_cadence: true, days_until_due: 0, days_since_last_interaction: 30 },
      },
      {
        ID: 4,
        firstname: 'Recent',
        lastname: 'Rui',
        relationship: { has_cadence: false, days_since_last_interaction: 0 },
      },
      {
        ID: 5,
        firstname: 'Quiet',
        lastname: 'Quinn',
        relationship: { has_cadence: false },
      },
      {
        ID: 6,
        firstname: 'Ago',
        lastname: 'Ada',
        relationship: { has_cadence: false, days_since_last_interaction: 3 },
      },
    ],
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Overdue Olive')).toBeInTheDocument());
  expect(screen.getByText('5 days overdue')).toBeInTheDocument();
  expect(screen.getByText('Due in 4 days')).toBeInTheDocument();
  expect(screen.getByText('Due today')).toBeInTheDocument();
  expect(screen.getByText('Last talked today')).toBeInTheDocument();
  expect(screen.getByText('No interactions yet')).toBeInTheDocument();
  expect(screen.getByText('Last talked 3 days ago')).toBeInTheDocument();
});

test('Stay in Touch pluralizes the last-talked and due-in lines', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    random_contacts: [
      {
        ID: 1,
        firstname: 'One',
        lastname: 'Day',
        relationship: { has_cadence: true, days_until_due: 1, days_since_last_interaction: 1 },
      },
    ],
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('One Day')).toBeInTheDocument());
  expect(screen.getByText('Due in 1 day')).toBeInTheDocument();
});

test('Stay in Touch falls back to a generic reason on an older server', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    random_contacts: [{ ID: 1, firstname: 'Legacy', lastname: 'Lena' }],
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('Legacy Lena')).toBeInTheDocument());
  expect(screen.getByText('Keep in touch')).toBeInTheDocument();
});

// Issue #1915: an offline reload should name the offline condition, never
// surface the raw browser fetch error to the user.
test('an offline dashboard load shows the offline message, not the raw fetch error', async () => {
  const original = Object.getOwnPropertyDescriptor(window.navigator, 'onLine');
  Object.defineProperty(window.navigator, 'onLine', { configurable: true, value: false });
  try {
    silenceAppConsoleErrors();
    getDashboardMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));

    renderPage();

    expect(await screen.findByText(i18n.t('common.offlineMessage'))).toBeInTheDocument();
    expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
  } finally {
    if (original) Object.defineProperty(window.navigator, 'onLine', original);
  }
});

// Issue #2681: an upcoming birthday said "(41 years old)" for the age they have
// not reached yet. It is the age they will turn; only today's reads as "years old".
test('an upcoming birthday says it turns the new age, not "years old"', async () => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(2026, 10, 17, 12, 0));
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    birthdays: [
      { type: 'contact', name: 'Ahead Person', birthday: '1985-11-21', contact_id: 1 },
      { type: 'contact', name: 'Today Person', birthday: '1985-11-17', contact_id: 2 },
    ],
    birthdays_total: 2,
  });

  renderPage();

  await screen.findByText('Ahead Person');
  expect(screen.getByText(/\(turns 41\)/)).toBeInTheDocument();
  expect(screen.getByText(/\(41 years old\)/)).toBeInTheDocument();
});

// Issue #3254: the one-line summary strip.
test('summary line joins non-zero parts and omits zeros', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    contacts_total: 25,
    favorites_total: 0,
    reminders_due_week_total: 1,
  });
  renderPage();
  const line = await screen.findByTestId('dashboard-summary');
  expect(line).toHaveTextContent('25 people · 1 reminder this week');
  expect(line.textContent).not.toMatch(/favorite/);
  expect(within(line).queryByRole('button')).toBeNull();
  expect(within(line).queryByRole('link')).toBeNull();
});

test('summary line renders nothing when every count is zero', async () => {
  getDashboardMock.mockResolvedValue(emptyDashboard());
  renderPage();
  await waitFor(() => expect(screen.getByText(NO_BIRTHDAYS)).toBeInTheDocument());
  expect(screen.queryByTestId('dashboard-summary')).toBeNull();
});

// Older servers predate the summary counts (#3254); treating them as zero
// keeps the strip absent rather than rendering NaN or undefined.
test('summary line treats missing counts from an older server as zero', async () => {
  const legacy: Partial<DashboardResponse> = emptyDashboard();
  delete legacy.contacts_total;
  delete legacy.favorites_total;
  delete legacy.reminders_due_week_total;
  getDashboardMock.mockResolvedValue(legacy as DashboardResponse);
  renderPage();
  await waitFor(() => expect(screen.getByText(NO_BIRTHDAYS)).toBeInTheDocument());
  expect(screen.queryByTestId('dashboard-summary')).toBeNull();
});

test('summary line is singular for 1 and plural otherwise, with no extra request', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    contacts_total: 1,
    favorites_total: 3,
    reminders_due_week_total: 2,
  });
  renderPage();
  expect(await screen.findByTestId('dashboard-summary')).toHaveTextContent(
    '1 person · 3 favourites · 2 reminders this week',
  );
  expect(getDashboardMock).toHaveBeenCalledTimes(1);
});

test('summary line uses the active locale plural forms', async () => {
  await i18n.changeLanguage('de');
  try {
    getDashboardMock.mockResolvedValue({
      ...emptyDashboard(),
      contacts_total: 1,
      favorites_total: 2,
      reminders_due_week_total: 1,
    });
    renderPage();
    expect(await screen.findByTestId('dashboard-summary')).toHaveTextContent(
      '1 Person · 2 Favoriten · 1 Erinnerung diese Woche',
    );
  } finally {
    await i18n.changeLanguage('en');
  }
});

// Issue #3839: a pet's derived birthday links to the entity, not a contact.
test('a pet birthday row links to the pet entity and is labelled as a pet', async () => {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    birthdays: [
      {
        type: 'pet',
        kind: 'pet',
        name: 'Rex',
        birthday: '2019-08-20',
        contact_id: 0,
        entity_id: 'ent-1',
        next_date: '2026-08-20',
        age: 7,
      },
      { type: 'contact', name: 'Bea Birthday', birthday: '--08-21', contact_id: 1 },
    ],
    birthdays_total: 2,
  });

  renderPage();

  const petLink = await screen.findByRole('link', { name: /^Rex/ });
  expect(petLink).toHaveAttribute('href', '/entities/ent-1');
  expect(within(petLink).getByText('Pet')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /^Bea Birthday/ })).toHaveAttribute(
    'href',
    '/contacts/1',
  );
  expect(
    within(screen.getByRole('link', { name: /^Bea Birthday/ })).queryByText('Pet'),
  ).not.toBeInTheDocument();
});

test('the dashboard composite is requested with pet birthdays included', async () => {
  getDashboardMock.mockResolvedValue(emptyDashboard());
  renderPage();
  await waitFor(() => expect(getDashboardMock).toHaveBeenCalled());
  expect(getDashboardMock).toHaveBeenCalledWith({ includePets: true });
});

async function renderOneReminder() {
  getDashboardMock.mockResolvedValue({
    ...emptyDashboard(),
    upcoming_reminders: [{ ...dashboardReminder(9, 'Call Nicky'), by_mail: true }],
    upcoming_reminders_total: 1,
  });
  renderPage();
  return screen.findByRole('link', { name: 'Call Nicky' });
}

test('a reminder card title is a link to its contact, with no controls nested in it (WCAG 2.1.1, #4383)', async () => {
  const link = await renderOneReminder();

  expect(link).toHaveAttribute('href', '/contacts/3');
  expect(link.querySelector('input, button, [role="button"], .MuiChip-root')).toBeNull();
});

test('a modified click on a reminder link leaves the current page alone (#4383)', async () => {
  const link = await renderOneReminder();

  fireEvent.click(link, { ctrlKey: true });

  expect(screen.queryByText('CONTACT DETAIL PAGE')).not.toBeInTheDocument();
});

test('clicking a reminder link opens its contact (#4383)', async () => {
  fireEvent.click(await renderOneReminder());

  expect(await screen.findByText('CONTACT DETAIL PAGE')).toBeInTheDocument();
});

test('clicking elsewhere on a reminder card still opens its contact (#4383)', async () => {
  await renderOneReminder();

  fireEvent.click(screen.getByText('Contact 9'));

  expect(await screen.findByText('CONTACT DETAIL PAGE')).toBeInTheDocument();
});
