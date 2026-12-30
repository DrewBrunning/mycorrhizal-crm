import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider, formatDateWithFormat, getDateFormat } from '../DateFormatProvider';
import { pickDate } from '../testSupport/dateField';
import EditTimelineItemDialog, { type TimelineItemValues } from './EditTimelineItemDialog';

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
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

const contactsResponse = () => ({
  contacts: [
    { ID: 5, uid: 'uid-5', firstname: 'Alice', lastname: 'Anderson' },
    { ID: 6, uid: 'uid-6', firstname: 'Bob', lastname: 'Brown' },
  ],
  total: 2,
  page: 1,
  limit: 40,
});

// T6: When opened in note mode with an already-assigned contact, the dialog
// shows the contact name in a Chip and the Autocomplete is visible for
// changing the assignment.
test('renders assigned contact name when opened with noteContactId and noteContactName', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={{
            noteContent: 'Test note content',
            noteDate: '2026-01-01',
            noteContactId: 5,
            noteContactName: 'Alice Anderson',
          }}
          onChange={vi.fn()}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  await waitFor(() => {
    expect(screen.getByText('Assigned to Alice Anderson')).toBeDefined();
  });

  // The content and date fields are present
  expect(screen.getByDisplayValue('Test note content')).toBeDefined();
  expect(screen.getByLabelText('Date')).toHaveValue(
    formatDateWithFormat('2026-01-01', getDateFormat()),
  );
});

// T6b: When the contact has no assignment, the dialog shows no Chip and
// the Autocomplete placeholder is visible.
test('shows no contact chip when note has no assignment', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={{
            noteContent: 'No contact',
            noteDate: '2026-01-01',
          }}
          onChange={vi.fn()}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  await waitFor(() => {
    expect(screen.queryByText('Assigned to')).toBeNull();
  });

  // The assign-to-contact Autocomplete placeholder is present
  expect(screen.getByPlaceholderText('Search contacts...')).toBeDefined();
});

// The delete action is guarded by window.confirm; both outcomes need pinning
// so a refactor cannot silently make Delete unconditional.
test('delete calls onDelete only when the confirmation is accepted', () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onDelete = vi.fn();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={onDelete}
          type="note"
          values={{ noteContent: 'Delete me', noteDate: '2026-01-01' }}
          onChange={vi.fn()}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(confirmSpy).toHaveBeenCalled();
  expect(onDelete).toHaveBeenCalledTimes(1);
  confirmSpy.mockRestore();
});

test('delete does nothing when the confirmation is declined', () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onDelete = vi.fn();
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={onDelete}
          type="note"
          values={{ noteContent: 'Keep me', noteDate: '2026-01-01' }}
          onChange={vi.fn()}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(confirmSpy).toHaveBeenCalled();
  expect(onDelete).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

// Activity mode is a wholly separate render branch from note mode.
test('activity mode renders the activity fields and Save calls onSave', () => {
  const onSave = vi.fn();

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={onSave}
          onDelete={vi.fn()}
          type="activity"
          values={{ activityTitle: 'Coffee', activityLocation: 'Cafe' }}
          onChange={vi.fn()}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  expect(screen.getByDisplayValue('Coffee')).toBeDefined();
  expect(screen.getByDisplayValue('Cafe')).toBeDefined();
  expect(screen.getByText('Edit activity')).toBeDefined();

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(onSave).toHaveBeenCalledTimes(1);
});

test('editing the note content and date reports the changes upward', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onChange = vi.fn();

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={{ noteContent: '', noteDate: '' }}
          onChange={onChange}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  fireEvent.change(screen.getByLabelText('Content'), { target: { value: 'updated body' } });
  expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ noteContent: 'updated body' }));

  await pickDate('Date', '2026-03-03');
  expect(onChange).toHaveBeenCalledWith(expect.objectContaining({ noteDate: '2026-03-03' }));
});

test('clearing the assigned contact removes the assignment', () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onChange = vi.fn();

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={{
            noteContent: 'x',
            noteDate: '2026-01-01',
            noteContactId: 5,
            noteContactName: 'Alice Anderson',
          }}
          onChange={onChange}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  // The assignment Chip's delete affordance.
  fireEvent.click(screen.getByTestId('CancelIcon'));

  expect(onChange).toHaveBeenCalledWith(
    expect.objectContaining({ noteContactId: undefined, noteContactName: undefined }),
  );
});

// Issue #1780: every activity field change propagates (and thus arms the
// discard guard) -- description, location, date, and the contact picker.
test('editing each activity field calls onChange', async () => {
  const onChange = vi.fn();
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="activity"
          values={{
            activityTitle: 'Coffee',
            activityDescription: '',
            activityLocation: '',
            activityDate: '2026-01-01',
            activityContacts: [],
          }}
          onChange={onChange}
          allContacts={[{ ID: 7, firstname: 'Ada', lastname: 'Lovelace' }]}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  fireEvent.change(screen.getByLabelText('Description'), { target: { value: 'Long chat' } });
  fireEvent.change(screen.getByLabelText('Location'), { target: { value: 'Cafe' } });
  await pickDate('Date', '2026-02-02', '2026-01-01');
  fireEvent.mouseDown(screen.getByRole('combobox'));
  fireEvent.click(await screen.findByRole('option', { name: 'Ada Lovelace' }));

  expect(onChange).toHaveBeenCalledTimes(4);
});

// Issue #4491: the assignee is looked up by ID, not searched for in a page of
// contacts, which the server caps at 100.
function NoteDialogWithState({ initial }: { initial: TimelineItemValues }) {
  const [values, setValues] = useState(initial);
  return (
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={values}
          onChange={setValues}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>
  );
}

// Serves the picker's contact list, which never holds contact 250, and the
// single-contact endpoint. Returns every requested URL.
function mockAssigneeFetch(contactReply: () => object) {
  const requested: URL[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost');
      requested.push(url);
      if (url.pathname.endsWith('/contacts')) {
        return { ok: true, json: async () => ({ ...contactsResponse(), next_cursor: 'more' }) };
      }
      if (url.pathname.endsWith('/contacts/250')) return contactReply();
      throw new Error(`unexpected fetch: ${input}`);
    }),
  );
  return requested;
}

const unresolvedNote: TimelineItemValues = {
  noteContent: 'Note text',
  noteDate: '2026-01-01',
  noteContactId: 250,
};

test('names an assignee outside the first 100 contacts with one lookup by ID (#4491)', async () => {
  const requested = mockAssigneeFetch(() => ({
    ok: true,
    json: async () => ({
      id: 250,
      uid: 'uid-250',
      card: {
        name: {
          components: [
            { kind: 'given', value: 'Zoe' },
            { kind: 'surname', value: 'Zimmer' },
          ],
        },
        nicknames: [{ name: 'Zee' }],
      },
      crm: {},
    }),
  }));

  render(<NoteDialogWithState initial={unresolvedNote} />);

  expect(await screen.findByText('Assigned to Zoe "Zee" Zimmer')).toBeInTheDocument();
  expect(screen.getByDisplayValue('Note text')).toBeInTheDocument();
  expect(requested.filter((url) => url.pathname.endsWith('/contacts/250'))).toHaveLength(1);
  // Only the picker's own short list is loaded besides.
  const listLimits = requested
    .filter((url) => url.pathname.endsWith('/contacts'))
    .map((url) => url.searchParams.get('limit'));
  expect(new Set(listLimits)).toEqual(new Set(['40']));
});

test('leaves the assignee name empty when the lookup by ID fails (#4491)', async () => {
  const requested = mockAssigneeFetch(() => ({
    ok: false,
    status: 404,
    json: async () => ({ error: 'Contact not found' }),
  }));

  render(<NoteDialogWithState initial={unresolvedNote} />);

  await waitFor(() =>
    expect(requested.some((url) => url.pathname.endsWith('/contacts/250'))).toBe(true),
  );
  // The picker still loads, and no name or error replaces the missing one.
  await waitFor(() => expect(screen.queryByRole('progressbar')).toBeNull());
  expect(screen.queryByText(/Assigned to/)).toBeNull();
  expect(screen.queryByText('Contact not found')).toBeNull();
  expect(screen.getByDisplayValue('Note text')).toBeInTheDocument();
});

// Holds the lookup reply until the returned release() is called.
function mockHeldAssigneeFetch() {
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  const reply = {
    ok: true,
    json: async () => {
      await held;
      return {
        id: 250,
        uid: 'uid-250',
        card: { name: { components: [{ kind: 'given', value: 'Zoe' }] } },
        crm: {},
      };
    },
  };
  mockAssigneeFetch(() => reply);
  return async () => {
    await act(async () => {
      release();
      await held;
      // Let the late answer run through the dialog.
      await new Promise((resolve) => setTimeout(resolve, 0));
    });
  };
}

test('a late assignee lookup keeps the text typed meanwhile (#4491)', async () => {
  const release = mockHeldAssigneeFetch();
  render(<NoteDialogWithState initial={unresolvedNote} />);

  fireEvent.change(screen.getByDisplayValue('Note text'), { target: { value: 'Newer text' } });
  await release();

  expect(await screen.findByText(/Assigned to Zoe/)).toBeInTheDocument();
  expect(screen.getByDisplayValue('Newer text')).toBeInTheDocument();
});

test('a late assignee lookup does not replace a contact picked meanwhile (#4491)', async () => {
  const release = mockHeldAssigneeFetch();
  render(<NoteDialogWithState initial={unresolvedNote} />);

  fireEvent.mouseDown(screen.getByRole('combobox'));
  const [option] = await screen.findAllByRole('option');
  const picked = option.textContent ?? '';
  fireEvent.click(option);
  await release();

  expect(screen.getByText(`Assigned to ${picked}`)).toBeInTheDocument();
  expect(screen.queryByText(/Assigned to Zoe/)).toBeNull();
});

test('a lookup that answers after the dialog closed changes nothing (#4491)', async () => {
  const release = mockHeldAssigneeFetch();
  const onChange = vi.fn();
  const dialog = (open: boolean) => (
    <SnackbarProvider>
      <DateFormatProvider>
        <EditTimelineItemDialog
          open={open}
          onClose={vi.fn()}
          onSave={vi.fn()}
          onDelete={vi.fn()}
          type="note"
          values={unresolvedNote}
          onChange={onChange}
          allContacts={[]}
        />
      </DateFormatProvider>
    </SnackbarProvider>
  );
  const { rerender } = render(dialog(true));

  rerender(dialog(false));
  await release();

  expect(onChange).not.toHaveBeenCalled();
});

test('names an imported assignee that only has a full name (#4491)', async () => {
  mockAssigneeFetch(() => ({
    ok: true,
    json: async () => ({ id: 250, uid: 'uid-250', card: { name: { full: 'Acme Desk' } }, crm: {} }),
  }));

  render(<NoteDialogWithState initial={unresolvedNote} />);

  expect(await screen.findByText('Assigned to Acme Desk')).toBeInTheDocument();
});
