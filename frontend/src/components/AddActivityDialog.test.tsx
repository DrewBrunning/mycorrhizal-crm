import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import {
  type ActivityImage,
  addContactToActivities,
  getActivities,
  uploadActivityImage,
} from '../api/activities';
import { ApiError } from '../api/client';
import {
  type Contact,
  type ContactRecordResponse,
  getContactRecord,
  getContacts,
} from '../api/contacts';
import { DateFormatProvider } from '../DateFormatProvider';
import i18n from '../i18n/config';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { pickDate } from '../testSupport/dateField';
import AddActivityDialog from './AddActivityDialog';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  // Issue #557: AddActivityDialog persists a draft to sessionStorage while
  // dirty. jsdom's sessionStorage is shared across tests in this file, so a
  // draft left behind by one test (e.g. a failed save, which deliberately
  // keeps the dialog open with its content intact) would otherwise leak into
  // the next test's fresh render.
  sessionStorage.clear();
  // The console-error spy installed by silenceAppConsoleErrors() must not
  // survive the test (issue #3468).
  vi.restoreAllMocks();
});

vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, getContacts: vi.fn(), getContactRecord: vi.fn() };
});

vi.mock('../api/activities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/activities')>();
  return {
    ...actual,
    getActivities: vi.fn(),
    addContactToActivities: vi.fn(),
    uploadActivityImage: vi.fn(),
  };
});

function contact(overrides: Partial<Contact> = {}): Contact {
  return { ID: 1, firstname: 'Alice', lastname: 'Johnson', ...overrides };
}

function contactRecord(overrides: Partial<ContactRecordResponse> = {}): ContactRecordResponse {
  return {
    id: 1,
    uid: 'uid-1',
    etag: 'etag-1',
    revision: 1,
    card: {
      name: {
        components: [
          { kind: 'given', value: 'Alice' },
          { kind: 'surname', value: 'Johnson' },
        ],
      },
    },
    crm: {},
    ...overrides,
  };
}

function activityImage(overrides: Partial<ActivityImage> = {}): ActivityImage {
  return {
    id: 9,
    uuid: 'i',
    activity_id: 42,
    mime_type: 'image/jpeg',
    width: 1,
    height: 1,
    size_bytes: 1,
    sensitivity: 'normal',
    taken_at: null,
    taken_date: null,
    created_at: '2026-01-01T00:00:00Z',
    file_url: '/f',
    thumbnail_url: '/t',
    ...overrides,
  };
}

beforeEach(() => {
  vi.mocked(getActivities).mockReset();
  vi.mocked(addContactToActivities).mockReset();
  vi.mocked(uploadActivityImage).mockReset();
  vi.mocked(uploadActivityImage).mockResolvedValue(activityImage());
  vi.mocked(getActivities).mockResolvedValue({
    activities: [
      { ID: 11, title: 'Group dinner', date: '2026-08-01T00:00:00Z' },
      { ID: 12, title: 'Hike', date: '2026-07-01T00:00:00Z' },
    ],
    next_cursor: '',
    limit: 50,
  } as never);
  vi.mocked(getContacts).mockReset();
  vi.mocked(getContacts).mockResolvedValue({ contacts: [contact()], next_cursor: '' } as never);
  vi.mocked(getContactRecord).mockReset();
  vi.mocked(getContactRecord).mockResolvedValue(contactRecord());
});

function renderDialog(props: Partial<React.ComponentProps<typeof AddActivityDialog>> = {}) {
  const defaults: React.ComponentProps<typeof AddActivityDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  return render(
    <DateFormatProvider>
      <AddActivityDialog {...defaults} />
    </DateFormatProvider>,
  );
}

test('renders the title, description, location, date, and contacts fields', async () => {
  renderDialog();
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  expect(screen.getByLabelText('Title *')).toBeInTheDocument();
  expect(screen.getByLabelText('Description')).toBeInTheDocument();
  expect(screen.getByLabelText('Location')).toBeInTheDocument();
  expect(screen.getByLabelText('Date *')).toBeInTheDocument();
  expect(screen.getByLabelText('Contacts')).toBeInTheDocument();
});

test('requires a title and date before saving', async () => {
  const onSave = vi.fn();
  renderDialog({ onSave });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: '' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  expect(screen.getByText('Title and date are required')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('saves with the entered title, description, location, and date', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  const onClose = vi.fn();
  renderDialog({ onSave, onClose });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee catchup' } });
  fireEvent.change(screen.getByLabelText('Description'), {
    target: { value: 'Talked about the new job' },
  });
  fireEvent.change(screen.getByLabelText('Location'), { target: { value: 'Blue Bottle' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(
      expect.objectContaining({
        title: 'Coffee catchup',
        description: 'Talked about the new job',
        location: 'Blue Bottle',
        contact_ids: [],
      }),
    ),
  );
  // The dialog closes itself (via the parent's onClose) once the save resolves.
  await waitFor(() => expect(onClose).toHaveBeenCalled());
});

test('preselects the contact passed via preselectedContactId', async () => {
  vi.mocked(getContactRecord).mockResolvedValue(
    contactRecord({
      id: 2,
      card: {
        name: {
          components: [
            { kind: 'given', value: 'Bob' },
            { kind: 'surname', value: 'Smith' },
          ],
        },
      },
    }),
  );

  renderDialog({ preselectedContactId: 2 });

  await waitFor(() => expect(screen.getByText('Bob Smith')).toBeInTheDocument());
  expect(getContactRecord).toHaveBeenCalledWith(2);
});

// Issue #3939: the old lookup searched the first 100 contacts, so a dashboard
// quick-add for someone outside that page saved the activity unlinked.
test('links a preselected contact that is not in the contact-list page', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact({ ID: 99, firstname: 'Other', lastname: 'Person' })],
    next_cursor: '',
  } as never);
  vi.mocked(getContactRecord).mockResolvedValue(
    contactRecord({
      id: 501,
      uid: 'uid-501',
      card: {
        name: {
          components: [
            { kind: 'given', value: 'Far' },
            { kind: 'surname', value: 'Away' },
          ],
        },
      },
    }),
  );
  const onSave = vi.fn().mockResolvedValue(undefined);

  renderDialog({ onSave, preselectedContactId: 501 });

  expect(await screen.findByText('Far Away')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [501] })),
  );
});

test('disables Save while the preselected contact is still loading', async () => {
  let resolveRecord: (record: ContactRecordResponse) => void = () => {};
  vi.mocked(getContactRecord).mockReturnValue(
    new Promise<ContactRecordResponse>((resolve) => {
      resolveRecord = resolve;
    }),
  );

  renderDialog({ preselectedContactId: 1 });
  await waitFor(() => expect(getContactRecord).toHaveBeenCalledWith(1));

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  await pickDate('Date *', '2026-05-01');
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();

  await act(async () => {
    resolveRecord(contactRecord());
  });
  await waitFor(() => expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled());
});

test('a failed preselected-contact load shows Retry and recovers on retry', async () => {
  silenceAppConsoleErrors();
  vi.mocked(getContactRecord)
    .mockRejectedValueOnce(new Error('boom'))
    .mockResolvedValueOnce(contactRecord({ id: 1 }));

  renderDialog({ preselectedContactId: 1 });

  expect(await screen.findByText("Couldn't load the selected contact.")).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));

  expect(await screen.findByText('Alice Johnson')).toBeInTheDocument();
  expect(screen.queryByText("Couldn't load the selected contact.")).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();
  expect(getContactRecord).toHaveBeenCalledTimes(2);
});

test('ignores a late preselected-contact answer for a previous contact', async () => {
  let resolveA: (record: ContactRecordResponse) => void = () => {};
  let resolveB: (record: ContactRecordResponse) => void = () => {};
  vi.mocked(getContactRecord).mockImplementation((id) =>
    id === 101
      ? new Promise<ContactRecordResponse>((resolve) => {
          resolveA = resolve;
        })
      : new Promise<ContactRecordResponse>((resolve) => {
          resolveB = resolve;
        }),
  );

  const view = render(
    <DateFormatProvider>
      <AddActivityDialog
        open
        onClose={vi.fn()}
        onSave={vi.fn().mockResolvedValue(undefined)}
        preselectedContactId={101}
      />
    </DateFormatProvider>,
  );
  await waitFor(() => expect(getContactRecord).toHaveBeenCalledWith(101));

  view.rerender(
    <DateFormatProvider>
      <AddActivityDialog
        open={false}
        onClose={vi.fn()}
        onSave={vi.fn().mockResolvedValue(undefined)}
        preselectedContactId={101}
      />
    </DateFormatProvider>,
  );
  view.rerender(
    <DateFormatProvider>
      <AddActivityDialog
        open
        onClose={vi.fn()}
        onSave={vi.fn().mockResolvedValue(undefined)}
        preselectedContactId={202}
      />
    </DateFormatProvider>,
  );
  await waitFor(() => expect(getContactRecord).toHaveBeenCalledWith(202));

  await act(async () => {
    resolveB(
      contactRecord({
        id: 202,
        card: {
          name: {
            components: [
              { kind: 'given', value: 'Bea' },
              { kind: 'surname', value: 'Second' },
            ],
          },
        },
      }),
    );
  });
  expect(await screen.findByText('Bea Second')).toBeInTheDocument();

  await act(async () => {
    resolveA(
      contactRecord({
        id: 101,
        card: {
          name: {
            components: [
              { kind: 'given', value: 'Ann' },
              { kind: 'surname', value: 'First' },
            ],
          },
        },
      }),
    );
  });
  expect(screen.queryByText('Ann First')).not.toBeInTheDocument();
  expect(screen.getByText('Bea Second')).toBeInTheDocument();
});

test('ignores a late preselected-contact failure after the dialog closes', async () => {
  const spy = silenceAppConsoleErrors();
  let rejectRequest: (error: Error) => void = () => {};
  vi.mocked(getContactRecord).mockImplementation((id) =>
    id === 101
      ? new Promise<ContactRecordResponse>((_, reject) => {
          rejectRequest = reject;
        })
      : Promise.resolve(
          contactRecord({
            id: 202,
            card: {
              name: {
                components: [
                  { kind: 'given', value: 'Bea' },
                  { kind: 'surname', value: 'Second' },
                ],
              },
            },
          }),
        ),
  );

  const view = renderDialog({ preselectedContactId: 101 });
  await waitFor(() => expect(getContactRecord).toHaveBeenCalledWith(101));
  view.rerender(
    <DateFormatProvider>
      <AddActivityDialog
        open={false}
        onClose={vi.fn()}
        onSave={vi.fn().mockResolvedValue(undefined)}
        preselectedContactId={101}
      />
    </DateFormatProvider>,
  );
  view.rerender(
    <DateFormatProvider>
      <AddActivityDialog
        open
        onClose={vi.fn()}
        onSave={vi.fn().mockResolvedValue(undefined)}
        preselectedContactId={202}
      />
    </DateFormatProvider>,
  );

  expect(await screen.findByText('Bea Second')).toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled());

  await act(async () => {
    rejectRequest(new Error('boom'));
  });

  expect(spy).toHaveBeenCalledWith('Failed to load preselected contact:', expect.any(Error));
  expect(screen.queryByText("Couldn't load the selected contact.")).not.toBeInTheDocument();
  expect(screen.getByText('Bea Second')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();
});

test('keeps contacts picked while the preselected load failed when retrying', async () => {
  silenceAppConsoleErrors();
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact({ ID: 2, firstname: 'Bob', lastname: 'Smith' })],
    next_cursor: '',
  } as never);
  vi.mocked(getContactRecord)
    .mockRejectedValueOnce(new Error('boom'))
    .mockResolvedValueOnce(contactRecord({ id: 1 }));
  const onSave = vi.fn().mockResolvedValue(undefined);

  renderDialog({ preselectedContactId: 1, onSave });
  expect(await screen.findByText("Couldn't load the selected contact.")).toBeInTheDocument();
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.mouseDown(screen.getByLabelText('Contacts'));
  fireEvent.click(await screen.findByRole('option', { name: 'Bob Smith' }));

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('Alice Johnson')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [1, 2] })),
  );
});

test('keeps contacts picked while the preselected load is still in flight', async () => {
  let resolveRecord: (record: ContactRecordResponse) => void = () => {};
  vi.mocked(getContactRecord).mockReturnValue(
    new Promise<ContactRecordResponse>((resolve) => {
      resolveRecord = resolve;
    }),
  );
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact({ ID: 2, firstname: 'Bob', lastname: 'Smith' })],
    next_cursor: '',
  } as never);
  const onSave = vi.fn().mockResolvedValue(undefined);

  renderDialog({ preselectedContactId: 1, onSave });
  await waitFor(() => expect(getContactRecord).toHaveBeenCalledWith(1));
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.mouseDown(screen.getByLabelText('Contacts'));
  fireEvent.click(await screen.findByRole('option', { name: 'Bob Smith' }));

  await act(async () => {
    resolveRecord(contactRecord({ id: 1 }));
  });
  expect(await screen.findByText('Alice Johnson')).toBeInTheDocument();
  await waitFor(() => expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [1, 2] })),
  );
});

test('removing the loaded preselected chip saves an unlinked activity', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ preselectedContactId: 1, onSave });

  expect(await screen.findByText('Alice Johnson')).toBeInTheDocument();
  fireEvent.click(screen.getByTestId('CancelIcon'));
  expect(screen.queryByText('Alice Johnson')).not.toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Solo coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [] })),
  );
});

test('no preselected contact skips the record lookup and Save works', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  expect(getContactRecord).not.toHaveBeenCalled();
  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [] })),
  );
});

test('a contact record without given or surname shows the display name on the chip', async () => {
  vi.mocked(getContactRecord).mockResolvedValue(
    contactRecord({
      id: 7,
      card: {
        name: { components: [{ kind: 'title', value: 'Dr.' }] },
        nicknames: [{ name: 'Buddy' }],
      },
    }),
  );

  renderDialog({ preselectedContactId: 7 });

  await waitFor(() => expect(screen.getByText('Dr. "Buddy"')).toBeInTheDocument());
});

test('a contact record with only a full name shows it on the chip', async () => {
  vi.mocked(getContactRecord).mockResolvedValue(
    contactRecord({ id: 7, card: { name: { full: 'Acme Corp' } } }),
  );

  renderDialog({ preselectedContactId: 7 });

  await waitFor(() => expect(screen.getByText('Acme Corp')).toBeInTheDocument());
});

test('a contact record with given and surname keeps its nickname on the chip', async () => {
  vi.mocked(getContactRecord).mockResolvedValue(
    contactRecord({
      id: 6,
      card: {
        name: {
          components: [
            { kind: 'given', value: 'Alice' },
            { kind: 'surname', value: 'Johnson' },
          ],
        },
        nicknames: [{ name: 'Al' }],
      },
    }),
  );

  renderDialog({ preselectedContactId: 6 });

  await waitFor(() => expect(screen.getByText('Alice "Al" Johnson')).toBeInTheDocument());
});

test('a contact record with only a given name or only a surname still forms the chip label', async () => {
  vi.mocked(getContactRecord).mockResolvedValueOnce(
    contactRecord({
      id: 8,
      card: { name: { components: [{ kind: 'surname', value: 'Solo' }] } },
    }),
  );
  const view = renderDialog({ preselectedContactId: 8 });
  expect(await screen.findByText('Solo')).toBeInTheDocument();
  view.unmount();

  vi.mocked(getContactRecord).mockResolvedValueOnce(
    contactRecord({
      id: 9,
      card: { name: { components: [{ kind: 'given', value: 'Solo' }] } },
    }),
  );
  renderDialog({ preselectedContactId: 9 });
  expect(await screen.findByText('Solo')).toBeInTheDocument();
});

test('selecting a contact from the autocomplete includes it in contact_ids', async () => {
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [contact({ ID: 3, firstname: 'Carol', lastname: 'Diaz' })],
    next_cursor: '',
  } as never);
  const onSave = vi.fn().mockResolvedValue(undefined);

  renderDialog({ onSave });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Lunch' } });
  fireEvent.mouseDown(screen.getByLabelText('Contacts'));
  fireEvent.click(await screen.findByRole('option', { name: 'Carol Diaz' }));

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ contact_ids: [3] })),
  );
});

test('a save failure keeps the dialog open and shows an error', async () => {
  const onSave = vi.fn().mockRejectedValue(new Error('boom'));
  const onClose = vi.fn();
  renderDialog({ onSave, onClose });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Will fail' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(screen.getByText('Failed to save activity')).toBeInTheDocument());
  expect(onClose).not.toHaveBeenCalled();
});

// Issue #4440: a failed save names the server's reason, and only falls back to
// a generic line, in the UI language, when the error has nothing to show.
async function saveFailingWith(error: unknown) {
  const onClose = vi.fn();
  renderDialog({ onSave: vi.fn().mockRejectedValue(error), onClose });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());
  const title = screen.getByLabelText(`${i18n.t('activityDialog.activityTitle')} *`);
  fireEvent.change(title, { target: { value: 'Will fail' } });
  fireEvent.click(screen.getByRole('button', { name: i18n.t('activityDialog.save') }));
  await waitFor(() => expect(title).toBeInvalid());
  expect(onClose).not.toHaveBeenCalled();
  return title;
}

test('a save failure shows the server message (#4440)', async () => {
  const title = await saveFailingWith(new ApiError('Contact not found', 'NOT_FOUND', 404));
  expect(title).toHaveAccessibleDescription('Contact not found');
});

test('a save validation failure shows the field details (#4440)', async () => {
  const title = await saveFailingWith(
    new ApiError('Request validation failed', 'VALIDATION_ERROR', 400, {
      Title: 'Title must be at most 200 characters',
    }),
  );
  expect(title).toHaveAccessibleDescription('Title must be at most 200 characters');
});

describe('localized save failure (#4440)', () => {
  afterEach(async () => {
    cleanup();
    await i18n.changeLanguage('en');
  });

  test.each(['de', 'es', 'fr', 'it', 'nl'])(
    'an error without a message shows the %s fallback',
    async (locale) => {
      await i18n.changeLanguage(locale);
      const title = await saveFailingWith(new Error('boom'));
      expect(title).not.toHaveAccessibleDescription('Failed to save activity');
      expect(title).not.toHaveAccessibleDescription(expect.stringContaining('boom'));
      const translated: unknown = i18n.getResource(
        locale,
        'translation',
        'activityDialog.saveFailed',
      );
      expect(translated).toEqual(expect.any(String));
      expect(title).toHaveAccessibleDescription(translated as string);
    },
  );
});

test('cancel closes the dialog without saving', async () => {
  const onSave = vi.fn();
  const onClose = vi.fn();
  renderDialog({ onSave, onClose });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

  expect(onSave).not.toHaveBeenCalled();
  expect(onClose).toHaveBeenCalled();
});

// Issue #557 item 3: a dirty activity is not silently discarded on Cancel.
test('cancel with typed fields asks for confirmation before discarding', async () => {
  const onClose = vi.fn();
  renderDialog({ onClose });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee catch-up' } });
  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();

  // "Keep editing" backs out without losing what was typed.
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() =>
    expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument(),
  );
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.getByLabelText('Title *')).toHaveValue('Coffee catch-up');

  // Confirming the discard actually closes.
  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));
  fireEvent.click(screen.getByRole('button', { name: 'Discard' }));
  expect(onClose).toHaveBeenCalledTimes(1);
});

// Issue #557 item 4: a draft persisted to sessionStorage turns a killed tab
// or a crash-and-retry into an interruption, not a loss.
test('a dirty draft survives an unmount/remount (tab close, crash recovery)', async () => {
  const { unmount } = renderDialog();
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Draft activity' } });
  await waitFor(() => expect(screen.getByLabelText('Title *')).toHaveValue('Draft activity'));

  unmount();

  renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Title *')).toHaveValue('Draft activity'));
});

// A successful save must not leave a stale draft behind to reappear the next
// time the dialog opens.
test('a successful save clears the draft', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  const { unmount } = renderDialog({ onSave });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Saved activity' } });
  await pickDate('Date *', '2026-01-01');
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(onSave).toHaveBeenCalled());

  unmount();

  renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Title *')).toBeInTheDocument());
  expect(screen.getByLabelText('Title *')).toHaveValue('');
});

// Issue #160 (GeoPulse): the dialog can be opened pre-filled from outside.
test('a prefill fills the location and date, and passes external_ref through to onSave', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({
    onSave,
    prefill: { location: 'Cafe Nero', date: '2026-09-20', externalRef: 'geopulse:stay:7' },
  });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  expect(screen.getByLabelText('Location')).toHaveValue('Cafe Nero');
  expect(screen.getByLabelText('Date *')).toHaveValue('20.09.2026');

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(onSave).toHaveBeenCalledWith({
      title: 'Coffee',
      description: '',
      location: 'Cafe Nero',
      date: '2026-09-20',
      contact_ids: [],
      external_ref: 'geopulse:stay:7',
    }),
  );
});

test('without a prefill external_ref is never sent', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0]).not.toHaveProperty('external_ref');
});

test('a prefill without an externalRef sends none either', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave, prefill: { location: 'Somewhere' } });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Coffee' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0]).not.toHaveProperty('external_ref');
  expect(onSave.mock.calls[0][0].location).toBe('Somewhere');
});

test('the user can still edit a prefilled location, and a re-render does not re-apply the prefill', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  const view = renderDialog({
    onSave,
    prefill: { location: 'Cafe Nero', date: '2026-09-20', externalRef: 'geopulse:stay:7' },
  });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Location'), { target: { value: 'Cafe Nero, Leeds' } });
  // A parent re-rendering with a structurally-identical (but new) prefill object.
  view.rerender(
    <DateFormatProvider>
      <AddActivityDialog
        open
        onClose={vi.fn()}
        onSave={onSave}
        prefill={{ location: 'Cafe Nero', date: '2026-09-20', externalRef: 'geopulse:stay:7' }}
      />
    </DateFormatProvider>,
  );

  expect(screen.getByLabelText('Location')).toHaveValue('Cafe Nero, Leeds');
});

test('a prefilled location alone is not "unsaved work": Cancel closes without a confirmation', async () => {
  const onClose = vi.fn();
  renderDialog({ onClose, prefill: { location: 'Cafe Nero', date: '2026-09-20' } });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

  await waitFor(() => expect(onClose).toHaveBeenCalled());
  expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument();
});

test('but a typed title in a prefilled dialog still asks before discarding', async () => {
  const onClose = vi.fn();
  renderDialog({ onClose, prefill: { location: 'Cafe Nero', date: '2026-09-20' } });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Half typed' } });
  fireEvent.click(screen.getByRole('button', { name: /cancel/i }));

  expect(onClose).not.toHaveBeenCalled();
  expect(await screen.findByText('Discard unsaved changes?')).toBeInTheDocument();
});

test('a prefilled dialog never writes a session draft', async () => {
  const { unmount } = renderDialog({ prefill: { location: 'Cafe Nero', date: '2026-09-20' } });
  await waitFor(() => expect(getContacts).toHaveBeenCalled());
  fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Half typed' } });
  unmount();

  expect(sessionStorage.length).toBe(0);
  renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Title *')).toBeInTheDocument());
  expect(screen.getByLabelText('Title *')).toHaveValue('');
});

// Issue #805: with the app on a data router, a dirty activity also guards
// *in-app route navigation* -- the blocker intercepts a drawer link /
// programmatic navigate / browser Back and asks before discarding, mirroring
// the Cancel/Escape path. These render the dialog under a real data router so
// the blocker machinery exists.
describe('AddActivityDialog in-app route navigation guard (issue #805)', () => {
  const draftKey = 'mycorrhizal:draft:activity-dialog:unassigned';

  function renderDialogInRouter() {
    const onClose = vi.fn();
    const router = createMemoryRouter(
      [
        {
          path: '/activities',
          element: (
            <AddActivityDialog
              open
              onClose={onClose}
              onSave={vi.fn().mockResolvedValue(undefined)}
            />
          ),
        },
        { path: '/notes', element: <div>notes page</div> },
      ],
      { initialEntries: ['/activities'] },
    );
    render(
      <DateFormatProvider>
        <RouterProvider router={router} />
      </DateFormatProvider>,
    );
    return { router, onClose };
  }

  async function typeDirtyActivity() {
    await waitFor(() => expect(screen.getByLabelText('Title *')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Title *'), {
      target: { value: 'Unplanned coffee catch-up' },
    });
    await waitFor(() =>
      expect(screen.getByLabelText('Title *')).toHaveValue('Unplanned coffee catch-up'),
    );
  }

  test('in-app navigation away from a dirty activity is suspended and asks before discarding', async () => {
    const { router } = renderDialogInRouter();
    await typeDirtyActivity();
    expect(sessionStorage.getItem(draftKey)).not.toBeNull();

    // Simulate the browser Back button / a programmatic in-app navigation
    // while the dirty dialog is open.
    await act(async () => {
      void router.navigate('/notes');
    });

    expect(router.state.location.pathname).toBe('/activities');
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
    expect(screen.getByLabelText('Title *')).toHaveValue('Unplanned coffee catch-up');
  });

  test('Keep editing cancels the navigation and leaves the draft intact', async () => {
    const { router, onClose } = renderDialogInRouter();
    await typeDirtyActivity();

    await act(async () => {
      void router.navigate('/notes');
    });
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));

    expect(router.state.location.pathname).toBe('/activities');
    await waitFor(() => expect(screen.queryByText('Discard unsaved changes?')).toBeNull());
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Title *')).toHaveValue('Unplanned coffee catch-up');
    expect(sessionStorage.getItem(draftKey)).not.toBeNull();
  });

  test('Discard closes the dialog, clears the draft, and lets the navigation through', async () => {
    const { router, onClose } = renderDialogInRouter();
    await typeDirtyActivity();

    await act(async () => {
      void router.navigate('/notes');
    });
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Discard' }));

    await waitFor(() => expect(router.state.location.pathname).toBe('/notes'));
    expect(onClose).toHaveBeenCalledTimes(1);
    // A navigation discard is a real discard -- the draft must not reappear
    // the next time the dialog opens.
    expect(sessionStorage.getItem(draftKey)).toBeNull();
  });

  test('a clean activity does not block navigation', async () => {
    const { router } = renderDialogInRouter();
    await waitFor(() => expect(screen.getByLabelText('Title *')).toBeInTheDocument());

    await act(async () => {
      void router.navigate('/notes');
    });

    expect(router.state.location.pathname).toBe('/notes');
    expect(screen.queryByText('Discard unsaved changes?')).toBeNull();
  });
});

describe('add to existing activities (issue #2007)', () => {
  async function openExistingMode(
    props: Partial<React.ComponentProps<typeof AddActivityDialog>> = {},
  ) {
    renderDialog({ preselectedContactId: 1, ...props });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());
    fireEvent.click(screen.getByRole('button', { name: 'Add to existing' }));
  }

  test('no mode switch without a preselected contact', async () => {
    renderDialog();
    await waitFor(() => expect(getContacts).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: 'Add to existing' })).not.toBeInTheDocument();
  });

  test('switching mode lists activities and hides the new-activity fields', async () => {
    await openExistingMode();
    expect(await screen.findByText(/Group dinner/)).toBeInTheDocument();
    expect(screen.getByText(/Hike/)).toBeInTheDocument();
    expect(screen.queryByLabelText('Title *')).not.toBeInTheDocument();
  });

  test('selecting several activities adds the contact to all of them in one call', async () => {
    vi.mocked(addContactToActivities).mockResolvedValue({
      contact_id: 1,
      results: [
        { activity_id: 11, status: 'added' },
        { activity_id: 12, status: 'already_member' },
      ],
    });
    const onClose = vi.fn();
    const onAddedToExisting = vi.fn();
    await openExistingMode({ onClose, onAddedToExisting });

    const save = screen.getByRole('button', { name: /^add to selected$/i });
    expect(save).toBeDisabled();
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('checkbox', { name: /Hike/ }));
    fireEvent.click(save);

    await waitFor(() => expect(addContactToActivities).toHaveBeenCalledWith(1, [11, 12]));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(onAddedToExisting).toHaveBeenCalled();
  });

  test('a per-activity failure keeps the dialog open and names the activity', async () => {
    vi.mocked(addContactToActivities).mockResolvedValue({
      contact_id: 1,
      results: [
        { activity_id: 11, status: 'added' },
        { activity_id: 12, status: 'not_found' },
      ],
    });
    const onClose = vi.fn();
    await openExistingMode({ onClose });
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('checkbox', { name: /Hike/ }));
    fireEvent.click(screen.getByRole('button', { name: /^add to selected$/i }));

    expect(await screen.findByText(/could not be updated: Hike/i)).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  test('typed new-activity fields survive a mode round trip and still guard Cancel', async () => {
    renderDialog({ preselectedContactId: 1 });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());
    fireEvent.change(screen.getByLabelText('Title *'), {
      target: { value: 'Half typed' },
    });

    fireEvent.click(screen.getByRole('button', { name: 'Add to existing' }));
    await screen.findByText(/Group dinner/);
    // Dirty new-activity fields still trigger the discard guard from this mode.
    fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
    expect(await screen.findByText('Discard unsaved changes?')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /keep editing/i }));

    await waitFor(() =>
      expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument(),
    );
    fireEvent.click(screen.getByRole('button', { name: 'New activity' }));
    expect(screen.getByLabelText('Title *')).toHaveValue('Half typed');
  });

  test('selecting an activity makes Cancel ask before discarding', async () => {
    await openExistingMode();
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
    expect(await screen.findByText('Discard unsaved changes?')).toBeInTheDocument();
  });

  test('a failed activity search shows an error', async () => {
    vi.mocked(getActivities).mockRejectedValue(new Error('boom'));
    silenceAppConsoleErrors();
    await openExistingMode();
    expect(await screen.findByText('Failed to load activities')).toBeInTheDocument();
  });

  test('a failed add shows an error and keeps the dialog open', async () => {
    vi.mocked(addContactToActivities).mockRejectedValue(new Error('boom'));
    const onClose = vi.fn();
    await openExistingMode({ onClose });
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('button', { name: /^add to selected$/i }));
    expect(await screen.findByText('Failed to add to the selected activities')).toBeInTheDocument();
    expect(onClose).not.toHaveBeenCalled();
  });

  test('searching re-queries activities and unticking removes the selection', async () => {
    await openExistingMode();
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('checkbox', { name: /Group dinner/ }));
    expect(screen.getByRole('button', { name: /^add to selected$/i })).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Search activities'), { target: { value: 'hike' } });
    await waitFor(() =>
      expect(getActivities).toHaveBeenCalledWith(expect.objectContaining({ search: 'hike' })),
    );
  });

  test('an all-already-member result closes without refreshing the caller', async () => {
    vi.mocked(addContactToActivities).mockResolvedValue({
      contact_id: 1,
      results: [{ activity_id: 11, status: 'already_member' }],
    });
    const onClose = vi.fn();
    const onAddedToExisting = vi.fn();
    await openExistingMode({ onClose, onAddedToExisting });
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('button', { name: /^add to selected$/i }));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(onAddedToExisting).not.toHaveBeenCalled();
  });

  test('shows the empty state when there are no activities', async () => {
    vi.mocked(getActivities).mockResolvedValue({ next_cursor: '', limit: 50 } as never);
    await openExistingMode();
    await waitFor(() => expect(getActivities).toHaveBeenCalled());
    expect(await screen.findByText('No activities found')).toBeInTheDocument();
  });

  test('no mode switch for a prefilled dialog', async () => {
    renderDialog({ preselectedContactId: 1, prefill: { location: 'Cafe' } });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());
    expect(screen.queryByRole('button', { name: 'Add to existing' })).not.toBeInTheDocument();
  });

  test('a not_found id missing from the loaded list is reported by id', async () => {
    vi.mocked(addContactToActivities).mockResolvedValue({
      contact_id: 1,
      results: [{ activity_id: 999, status: 'not_found' }],
    });
    await openExistingMode();
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('button', { name: /^add to selected$/i }));
    expect(await screen.findByText(/could not be updated: 999/i)).toBeInTheDocument();
  });

  test('clicking the active mode again keeps it selected', async () => {
    await openExistingMode();
    fireEvent.click(screen.getByRole('button', { name: 'Add to existing' }));
    expect(await screen.findByText(/Group dinner/)).toBeInTheDocument();
  });

  test('a failed preselected-contact load does not block adding to existing activities', async () => {
    silenceAppConsoleErrors();
    vi.mocked(getContactRecord).mockRejectedValue(new Error('boom'));
    vi.mocked(addContactToActivities).mockResolvedValue({
      contact_id: 1,
      results: [{ activity_id: 11, status: 'added' }],
    });
    const onClose = vi.fn();
    renderDialog({ preselectedContactId: 1, onClose });

    expect(await screen.findByText("Couldn't load the selected contact.")).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Add to existing' }));
    fireEvent.click(await screen.findByRole('checkbox', { name: /Group dinner/ }));
    fireEvent.click(screen.getByRole('button', { name: /^add to selected$/i }));

    await waitFor(() => expect(addContactToActivities).toHaveBeenCalledWith(1, [11]));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
  });
});

test('a failed contact load is logged and does not break the dialog', async () => {
  const spy = silenceAppConsoleErrors();
  vi.mocked(getContacts).mockRejectedValue(new Error('boom'));
  renderDialog();
  await waitFor(() =>
    expect(spy).toHaveBeenCalledWith('Failed to fetch contacts:', expect.any(Error)),
  );
  expect(screen.getByLabelText('Title *')).toBeInTheDocument();
});

test('a failed preselected-contact load is logged, shows Retry, and does not break the dialog', async () => {
  const spy = silenceAppConsoleErrors();
  vi.mocked(getContactRecord).mockRejectedValue(new Error('boom'));
  renderDialog({ preselectedContactId: 1 });
  expect(await screen.findByText("Couldn't load the selected contact.")).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
  expect(screen.getByLabelText('Title *')).toBeInTheDocument();
  expect(spy).toHaveBeenCalledWith('Failed to load preselected contact:', expect.any(Error));
});

test('a closed dialog loads nothing', () => {
  renderDialog({ open: false, preselectedContactId: 1 });
  expect(getContacts).not.toHaveBeenCalled();
  expect(getContactRecord).not.toHaveBeenCalled();
  expect(getActivities).not.toHaveBeenCalled();
});

describe('activity images', () => {
  test('uploads the picked photos after the activity is created', async () => {
    const onSave = vi.fn().mockResolvedValue({ ID: 42 });
    renderDialog({ onSave });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());

    const file = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
    const input = screen.getByLabelText('Add photos');
    const inputClick = vi.fn();
    input.addEventListener('click', inputClick);
    fireEvent.click(screen.getByRole('button', { name: 'Add photos' }));
    expect(inputClick).toHaveBeenCalledTimes(1);
    fireEvent.change(input, { target: { files: [file] } });
    fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Trip' } });
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

    await waitFor(() => expect(uploadActivityImage).toHaveBeenCalledWith(42, file));
  });

  function renderControlledDialog(
    props: Partial<React.ComponentProps<typeof AddActivityDialog>> = {},
  ) {
    const onClose = vi.fn();
    const merged: React.ComponentProps<typeof AddActivityDialog> = {
      open: true,
      onClose: vi.fn(),
      onSave: vi.fn().mockResolvedValue(undefined),
      ...props,
    };
    let changeOpen: (open: boolean) => void = () => {};
    function Wrapper() {
      const [open, setOpen] = useState(true);
      changeOpen = setOpen;
      return (
        <DateFormatProvider>
          <AddActivityDialog
            {...merged}
            open={open}
            onClose={() => {
              onClose();
              setOpen(false);
            }}
          />
        </DateFormatProvider>
      );
    }
    render(<Wrapper />);
    return {
      onClose,
      setOpen: (open: boolean) => act(() => changeOpen(open)),
    };
  }

  // Issue #4112: a failed image upload must not turn the retry into a second
  // activity creation, and the upload error must be distinct from create failure.
  test('retrying a failed image upload does not create a second activity', async () => {
    const onSave = vi.fn().mockResolvedValue({ ID: 42 });
    const onClose = vi.fn();
    vi.mocked(uploadActivityImage).mockRejectedValueOnce(new Error('boom'));
    renderDialog({ onSave, onClose });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());

    const file = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
    fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [file] } });
    fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Trip' } });
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

    const uploadMessage = await screen.findByText(
      'The activity was saved, but some photos could not be uploaded. Try saving again.',
    );
    expect(uploadMessage.textContent).not.toBe('Failed to save activity');
    expect(screen.queryByText('Failed to save activity')).not.toBeInTheDocument();
    expect(screen.getByLabelText('Title *')).toBeDisabled();
    expect(screen.getByLabelText('Description')).toBeDisabled();
    expect(screen.getByLabelText('Location')).toBeDisabled();
    expect(screen.getByLabelText('Date *')).toBeDisabled();
    expect(screen.getByLabelText('End date (optional)')).toBeDisabled();
    expect(screen.getByLabelText('Contacts')).toBeDisabled();
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(uploadActivityImage).toHaveBeenCalledTimes(1);
    expect(uploadActivityImage).toHaveBeenCalledWith(42, file);

    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(uploadActivityImage).toHaveBeenCalledTimes(2);
    expect(uploadActivityImage).toHaveBeenNthCalledWith(1, 42, file);
    expect(uploadActivityImage).toHaveBeenNthCalledWith(2, 42, file);
  });

  // Issue #4112: a partly failed upload retries only the remaining file.
  test('two queued photos with the second failing once make three upload calls', async () => {
    const onSave = vi.fn().mockResolvedValue({ ID: 42 });
    const onClose = vi.fn();
    vi.mocked(uploadActivityImage)
      .mockResolvedValueOnce(activityImage())
      .mockRejectedValueOnce(new Error('boom'));
    renderDialog({ onSave, onClose });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());

    const first = new File(['x'], 'first.jpg', { type: 'image/jpeg' });
    const second = new File(['x'], 'second.jpg', { type: 'image/jpeg' });
    fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [first, second] } });
    fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Trip' } });
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

    await screen.findByText(
      'The activity was saved, but some photos could not be uploaded. Try saving again.',
    );
    expect(uploadActivityImage).toHaveBeenCalledTimes(2);
    expect(onSave).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    expect(uploadActivityImage).toHaveBeenCalledTimes(3);
    expect(vi.mocked(uploadActivityImage).mock.calls).toEqual([
      [42, first],
      [42, second],
      [42, second],
    ]);
    expect(onSave).toHaveBeenCalledTimes(1);
  });

  // Issue #4112: dismissing after a partial save keeps the created activity
  // (no retry, no undo), and reopening starts a new empty activity.
  test('closing after a partial save and reopening starts a new activity', async () => {
    const onSave = vi.fn().mockResolvedValueOnce({ ID: 42 }).mockResolvedValueOnce({ ID: 43 });
    vi.mocked(uploadActivityImage).mockRejectedValueOnce(new Error('boom'));
    const { onClose, setOpen } = renderControlledDialog({ onSave });
    await waitFor(() => expect(getContacts).toHaveBeenCalled());

    const photo = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
    fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [photo] } });
    fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'First activity' } });
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
    await screen.findByText(
      'The activity was saved, but some photos could not be uploaded. Try saving again.',
    );
    expect(onSave).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Discard' }));
    await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    await waitFor(() =>
      expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument(),
    );
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(onSave).toHaveBeenCalledTimes(1);
    expect(uploadActivityImage).toHaveBeenCalledTimes(1);

    setOpen(true);
    await waitFor(() => expect(screen.getByLabelText('Title *')).toHaveValue(''));
    expect(screen.queryByText(/photo selected/i)).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Title *'), { target: { value: 'Second activity' } });
    fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

    await waitFor(() => expect(onSave).toHaveBeenCalledTimes(2));
    expect(onSave.mock.calls[1][0].title).toBe('Second activity');
    expect(uploadActivityImage).toHaveBeenCalledTimes(1);
  });
});
