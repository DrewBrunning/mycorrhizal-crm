import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { type Circle, listCircles } from '../api/circles';
import { getContacts } from '../api/contacts';
import type { OccasionEvent } from '../api/occasionEvents';
import { useOccasionEventAttendees } from '../hooks/useOccasionEvents';
import OccasionEventAttendeesDialog from './OccasionEventAttendeesDialog';

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  vi.unstubAllGlobals();
});

vi.mock('../hooks/useOccasionEvents', () => ({
  useOccasionEventAttendees: vi.fn(),
}));

vi.mock('../api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/circles')>();
  return { ...actual, listCircles: vi.fn() };
});

vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, getContacts: vi.fn() };
});

const event: OccasionEvent = {
  id: 'ev-1',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  title: 'Summer BBQ',
  starts_at: '2026-07-04T15:00:00Z',
  sensitivity: 'normal',
};

type HookReturn = ReturnType<typeof useOccasionEventAttendees>;

function makeHookReturn(overrides: Partial<HookReturn> = {}): HookReturn {
  return {
    attendees: [
      {
        id: 'a-1',
        event_id: 'ev-1',
        entity_id: 'uid-1',
        contact_id: 3,
        contact_name: 'Alice',
        rsvp: 'pending',
      },
    ],
    loading: false,
    error: null,
    refresh: vi.fn(),
    handleAdd: vi.fn().mockResolvedValue(undefined),
    handleUpdateRsvp: vi.fn().mockResolvedValue(undefined),
    handleRemove: vi.fn().mockResolvedValue(undefined),
    suggestions: [],
    suggestionsLoading: false,
    loadSuggestions: vi.fn().mockResolvedValue(true),
    clearSuggestions: vi.fn(),
    ...overrides,
  };
}

beforeEach(() => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn());
  vi.mocked(listCircles).mockResolvedValue({
    circles: [
      { id: 'c1', name: 'Friends', created_at: '', updated_at: '' },
      { id: 'c2', name: 'Family', created_at: '', updated_at: '' },
    ],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [
      { ID: 3, uid: 'uid-1', firstname: 'Alice', lastname: 'Anders' },
      { ID: 5, uid: 'uid-5', firstname: 'Bob', lastname: 'Baker' },
      { ID: 6, uid: 'uid-6', firstname: 'Carol', lastname: 'Cole' },
    ],
    total: 3,
    next_cursor: '',
    limit: 100,
  } as never);
});

test('renders the attendee list and the RSVP hint', async () => {
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  expect(screen.getByText('Attendees — Summer BBQ')).toBeInTheDocument();
  expect(screen.getByText('Alice')).toBeInTheDocument();
  expect(
    screen.getByText('Record what each guest told you — no invitation is sent from here.'),
  ).toBeInTheDocument();
  await waitFor(() => expect(listCircles).toHaveBeenCalled());
});

test('shows the empty state when nobody is invited', () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ attendees: [] }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  expect(screen.getByText('No one invited yet.')).toBeInTheDocument();
});

test('changing the RSVP calls handleUpdateRsvp', async () => {
  const handleUpdateRsvp = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ handleUpdateRsvp }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.mouseDown(screen.getByRole('combobox', { name: /rsvp/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Declined' }));

  await waitFor(() => expect(handleUpdateRsvp).toHaveBeenCalledWith('uid-1', 'declined'));
});

test('removing an attendee calls handleRemove', async () => {
  const handleRemove = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ handleRemove }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.click(screen.getByRole('button', { name: /^Remove\b/ }));
  await waitFor(() => expect(handleRemove).toHaveBeenCalledWith('uid-1'));
});

test('selecting a circle and suggesting calls loadSuggestions', async () => {
  const loadSuggestions = vi.fn().mockResolvedValue(true);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ loadSuggestions }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  // The Suggest button is disabled until a circle is selected.
  expect(screen.getByRole('button', { name: 'Suggest' })).toBeDisabled();

  fireEvent.mouseDown(screen.getByRole('combobox', { name: /circles/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Friends' }));
  fireEvent.click(screen.getByRole('button', { name: 'Suggest' }));

  await waitFor(() => expect(loadSuggestions).toHaveBeenCalledWith(['c1']));
});

test('adds a suggested invitee', async () => {
  const handleAdd = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({
      handleAdd,
      suggestions: [{ contact_id: 5, contact_name: 'Bob', entity_id: 'uid-5' }],
    }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  expect(screen.getByText('Bob')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Add Bob' }));
  await waitFor(() => expect(handleAdd).toHaveBeenCalledWith('uid-5'));
});

test('surfaces an attendee action failure', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({ handleRemove: vi.fn().mockRejectedValue(new Error('boom')) }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.click(screen.getByRole('button', { name: /^Remove\b/ }));
  expect(await screen.findByText('Failed to update the attendee.')).toBeInTheDocument();
});

test('surfaces a load error from the hook', () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({ error: 'load boom', attendees: [] }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  expect(screen.getByText('load boom')).toBeInTheDocument();
});

// Error paths pinned directly: the per-file coverage ratchet showed these were
// only hit incidentally (by other test files, order-dependently), so a CI run
// that didn't exercise them read as a coverage drop.

test('a successful suggested add clears the suggestion list', async () => {
  const clearSuggestions = vi.fn();
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({
      clearSuggestions,
      suggestions: [{ contact_id: 5, contact_name: 'Bob', entity_id: 'uid-5' }],
    }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  clearSuggestions.mockClear(); // the open effect clears once on mount

  fireEvent.click(screen.getByRole('button', { name: 'Add Bob' }));
  await waitFor(() => expect(clearSuggestions).toHaveBeenCalledTimes(1));
});

test('a failed suggested add surfaces an error and keeps the suggestions', async () => {
  const clearSuggestions = vi.fn();
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({
      clearSuggestions,
      handleAdd: vi.fn().mockRejectedValue(new Error('boom')),
      suggestions: [{ contact_id: 5, contact_name: 'Bob', entity_id: 'uid-5' }],
    }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  clearSuggestions.mockClear();

  fireEvent.click(screen.getByRole('button', { name: 'Add Bob' }));
  expect(await screen.findByText('Failed to update the attendee.')).toBeInTheDocument();
  expect(clearSuggestions).not.toHaveBeenCalled();
});

test('a failed RSVP change surfaces an error', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({ handleUpdateRsvp: vi.fn().mockRejectedValue(new Error('boom')) }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.mouseDown(screen.getByRole('combobox', { name: /rsvp/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Declined' }));
  expect(await screen.findByText('Failed to update the attendee.')).toBeInTheDocument();
});

test('a failed circle load leaves the circle picker empty instead of crashing', async () => {
  vi.mocked(listCircles).mockRejectedValue(new Error('boom'));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  await waitFor(() => expect(listCircles).toHaveBeenCalled());
  fireEvent.mouseDown(screen.getByRole('combobox', { name: /circles/i }));
  expect(screen.queryByRole('option', { name: 'Friends' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Suggest' })).toBeDisabled();
});

// Issue #2178: invitees can be picked from contacts by search, not only via
// circles.

test('searching contacts and picking one adds them as an attendee', async () => {
  const handleAdd = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ handleAdd }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  const input = screen.getByRole('combobox', { name: /add contacts/i });
  fireEvent.focus(input);
  fireEvent.mouseDown(input);
  fireEvent.change(input, { target: { value: 'Bob' } });
  // Typing narrows the server search (debounced); picking before it fires
  // would clear the input and cancel it.
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ search: 'Bob' })),
  );
  fireEvent.click(await screen.findByRole('option', { name: 'Bob Baker' }));

  await waitFor(() => expect(handleAdd).toHaveBeenCalledWith('uid-5'));
});

test('picking several contacts adds each of them', async () => {
  const handleAdd = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ handleAdd }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  const input = screen.getByRole('combobox', { name: /add contacts/i });
  fireEvent.mouseDown(input);
  fireEvent.click(await screen.findByRole('option', { name: 'Bob Baker' }));
  await waitFor(() => expect(handleAdd).toHaveBeenCalledWith('uid-5'));
  fireEvent.mouseDown(input);
  fireEvent.click(await screen.findByRole('option', { name: 'Carol Cole' }));
  await waitFor(() => expect(handleAdd).toHaveBeenCalledWith('uid-6'));
});

test('already-invited contacts are not offered in the contact picker', async () => {
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.mouseDown(screen.getByRole('combobox', { name: /add contacts/i }));
  expect(await screen.findByRole('option', { name: 'Bob Baker' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Alice Anders' })).not.toBeInTheDocument();
});

test('a failed contact add surfaces an error', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({ handleAdd: vi.fn().mockRejectedValue(new Error('boom')) }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.mouseDown(screen.getByRole('combobox', { name: /add contacts/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Bob Baker' }));
  expect(await screen.findByText('Failed to update the attendee.')).toBeInTheDocument();
});

test('a failed contact search leaves the picker empty instead of crashing', async () => {
  vi.mocked(getContacts).mockRejectedValue(new Error('boom'));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  await waitFor(() => expect(getContacts).toHaveBeenCalled());
  fireEvent.mouseDown(screen.getByRole('combobox', { name: /add contacts/i }));
  expect(screen.queryByRole('option', { name: 'Bob Baker' })).not.toBeInTheDocument();
});

test('"Add everyone" adds every suggested member of the chosen circles', async () => {
  const handleAdd = vi.fn().mockResolvedValue(undefined);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({
      handleAdd,
      suggestions: [
        { contact_id: 5, contact_name: 'Bob', entity_id: 'uid-5' },
        { contact_id: 6, contact_name: 'Carol', entity_id: 'uid-6' },
      ],
    }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.click(screen.getByRole('button', { name: 'Add everyone (2)' }));
  await waitFor(() => expect(handleAdd).toHaveBeenCalledTimes(2));
  expect(handleAdd).toHaveBeenCalledWith('uid-5');
  expect(handleAdd).toHaveBeenCalledWith('uid-6');
});

test('with no circles, shows a hint instead of an empty circle picker', async () => {
  vi.mocked(listCircles).mockResolvedValue({ circles: [], total: 0, next_cursor: '', limit: 100 });
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  expect(
    await screen.findByText(
      'You have no circles yet. Create a circle to invite a group in one step, or search for contacts above.',
    ),
  ).toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: /^circles/i })).not.toBeInTheDocument();
});

test('"Add everyone" stops and reports an error when an add fails', async () => {
  const handleAdd = vi.fn().mockRejectedValue(new Error('boom'));
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({
      handleAdd,
      suggestions: [
        { contact_id: 5, contact_name: 'Bob', entity_id: 'uid-5' },
        { contact_id: 6, contact_name: 'Carol', entity_id: 'uid-6' },
      ],
    }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  fireEvent.click(screen.getByRole('button', { name: 'Add everyone (2)' }));

  expect(await screen.findByText('Failed to update the attendee.')).toBeInTheDocument();
  expect(handleAdd).toHaveBeenCalledTimes(1);
});

// Branch coverage for issue #2449: closed dialog, missing event, loading,
// partial API responses, and superseded contact searches.

test('a closed dialog fetches nothing and renders no content', () => {
  render(<OccasionEventAttendeesDialog open={false} onClose={vi.fn()} event={event} />);

  expect(screen.queryByText('Attendees — Summer BBQ')).not.toBeInTheDocument();
  expect(listCircles).not.toHaveBeenCalled();
  expect(getContacts).not.toHaveBeenCalled();
  expect(useOccasionEventAttendees).toHaveBeenCalledWith(undefined);
});

test('with no event the title renders without an event name', () => {
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={null} />);

  expect(screen.getByRole('dialog')).toHaveTextContent(/^Attendees/);
  expect(screen.queryByText(/Summer BBQ/)).not.toBeInTheDocument();
  expect(useOccasionEventAttendees).toHaveBeenCalledWith(undefined);
});

test('shows a loading message while the first attendee fetch is in flight', () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(
    makeHookReturn({ attendees: [], loading: true }),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  expect(screen.getByText('Loading…')).toBeInTheDocument();
  expect(screen.queryByText('No one invited yet.')).not.toBeInTheDocument();
});

test('keeps showing attendees while a refetch is loading', () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ loading: true }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  expect(screen.getByText('Alice')).toBeInTheDocument();
  expect(screen.queryByText('Loading…')).not.toBeInTheDocument();
});

test('a circle response without a circles list is treated as no circles', async () => {
  vi.mocked(listCircles).mockResolvedValue({ total: 0, next_cursor: '', limit: 100 } as never);
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  expect(await screen.findByText(/You have no circles yet/)).toBeInTheDocument();
});

test('a slow contact search that was superseded does not overwrite newer results', async () => {
  let resolveStale: (value: never) => void = () => {};
  const stale = new Promise<never>((resolve) => {
    resolveStale = resolve;
  });
  vi.mocked(getContacts).mockReturnValueOnce(stale);
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [{ ID: 5, uid: 'uid-5', firstname: 'Bob', lastname: 'Baker' }],
    total: 1,
    next_cursor: '',
    limit: 100,
  } as never);
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  // The empty-search request is in flight (and unanswered) before the user types.
  await waitFor(() => expect(getContacts).toHaveBeenCalledTimes(1));
  const input = screen.getByRole('combobox', { name: /add contacts/i });
  fireEvent.focus(input);
  fireEvent.mouseDown(input);
  fireEvent.change(input, { target: { value: 'Bob' } });
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ search: 'Bob' })),
  );
  fireEvent.keyDown(input, { key: 'ArrowDown' });
  expect(await screen.findByRole('option', { name: 'Bob Baker' })).toBeInTheDocument();

  // The first (empty-search) request now answers late with a different list.
  resolveStale({
    contacts: [{ ID: 6, uid: 'uid-6', firstname: 'Carol', lastname: 'Cole' }],
    total: 1,
    next_cursor: '',
    limit: 100,
  } as never);
  await new Promise((r) => setTimeout(r, 0));

  expect(screen.getByRole('option', { name: 'Bob Baker' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Carol Cole' })).not.toBeInTheDocument();
});

test('a superseded contact search that fails does not clear newer results', async () => {
  let rejectStale: (reason: Error) => void = () => {};
  const stale = new Promise<never>((_resolve, reject) => {
    rejectStale = reject;
  });
  vi.mocked(getContacts).mockReturnValueOnce(stale);
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [{ ID: 5, uid: 'uid-5', firstname: 'Bob', lastname: 'Baker' }],
    total: 1,
    next_cursor: '',
    limit: 100,
  } as never);
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  // The empty-search request is in flight (and unanswered) before the user types.
  await waitFor(() => expect(getContacts).toHaveBeenCalledTimes(1));
  const input = screen.getByRole('combobox', { name: /add contacts/i });
  fireEvent.focus(input);
  fireEvent.mouseDown(input);
  fireEvent.change(input, { target: { value: 'Bob' } });
  await waitFor(() =>
    expect(getContacts).toHaveBeenCalledWith(expect.objectContaining({ search: 'Bob' })),
  );
  fireEvent.keyDown(input, { key: 'ArrowDown' });
  expect(await screen.findByRole('option', { name: 'Bob Baker' })).toBeInTheDocument();

  rejectStale(new Error('late failure'));
  await new Promise((r) => setTimeout(r, 0));

  expect(screen.getByRole('option', { name: 'Bob Baker' })).toBeInTheDocument();
});

// #2687: "no suggestions" is an answer to a Suggest request, not a default.
async function selectFriends() {
  fireEvent.mouseDown(screen.getByRole('combobox', { name: /circles/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Friends' }));
}

test('does not claim there are no suggestions before Suggest is pressed', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn());
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  await selectFriends();
  expect(screen.queryByText('No new suggestions from those circles.')).not.toBeInTheDocument();
});

test('says there are no new suggestions once a Suggest request returned none', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn());
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  await selectFriends();
  fireEvent.click(screen.getByRole('button', { name: 'Suggest' }));
  expect(await screen.findByText('No new suggestions from those circles.')).toBeInTheDocument();
});

test('hides the no-suggestions message again when the circle selection changes', async () => {
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn());
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  await selectFriends();
  fireEvent.click(screen.getByRole('button', { name: 'Suggest' }));
  await screen.findByText('No new suggestions from those circles.');
  fireEvent.mouseDown(screen.getByRole('combobox', { name: /circles/i }));
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));
  await waitFor(() =>
    expect(screen.queryByText('No new suggestions from those circles.')).not.toBeInTheDocument(),
  );
});

test('a failed Suggest request does not claim there are no suggestions', async () => {
  const loadSuggestions = vi.fn().mockResolvedValue(false);
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ loadSuggestions }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  await selectFriends();
  fireEvent.click(screen.getByRole('button', { name: 'Suggest' }));
  await waitFor(() => expect(loadSuggestions).toHaveBeenCalled());
  expect(screen.queryByText('No new suggestions from those circles.')).not.toBeInTheDocument();
});

test('an attendee action failure is announced as an alert', async () => {
  const handleRemove = vi.fn().mockRejectedValue(new Error('boom'));
  vi.mocked(useOccasionEventAttendees).mockReturnValue(makeHookReturn({ handleRemove }));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);
  fireEvent.click(screen.getByRole('button', { name: /^Remove\b/ }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Failed to update the attendee.');
});

// Issue #4491: the server caps a page at 100 circles. These go through the real
// listCircles with a stubbed fetch, so they hold wherever the paging lives.
type CircleReply = { ok: boolean; status: number; json: () => Promise<unknown> };

async function serveCircles(
  respond: (cursor: string | null) => CircleReply | Promise<CircleReply>,
) {
  const actual = await vi.importActual<typeof import('../api/circles')>('../api/circles');
  vi.mocked(listCircles).mockImplementation(actual.listCircles);
  const fetchMock = vi.fn(async (input: string) => {
    const url = new URL(input, 'http://localhost');
    if (!url.pathname.endsWith('/circles')) throw new Error(`unexpected fetch: ${input}`);
    return respond(url.searchParams.get('cursor'));
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

function circlePage(from: number, to: number, nextCursor = ''): CircleReply {
  const circles: Circle[] = [];
  for (let i = from; i <= to; i++) {
    circles.push({ id: `c${i}`, name: `Circle ${i}`, created_at: '', updated_at: '' });
  }
  return {
    ok: true,
    status: 200,
    json: async () => ({ circles, total: to, next_cursor: nextCursor, limit: 100 }),
  };
}

function typeCircle(name: string) {
  const input = screen.getByRole('combobox', { name: /circles/i });
  fireEvent.mouseDown(input);
  fireEvent.change(input, { target: { value: name } });
}

test('offers a circle from the second page (#4491)', async () => {
  const fetchMock = await serveCircles((cursor) =>
    cursor === 'p2' ? circlePage(101, 101) : circlePage(1, 100, 'p2'),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  typeCircle('Circle 101');
  expect(await screen.findByRole('option', { name: 'Circle 101' })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledTimes(2);
});

test('loads 100 circles with one request (#4491)', async () => {
  const fetchMock = await serveCircles(() => circlePage(1, 100));
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  typeCircle('Circle 100');
  expect(await screen.findByRole('option', { name: 'Circle 100' })).toBeInTheDocument();
  expect(fetchMock).toHaveBeenCalledTimes(1);
});

test('offers no partial circle list when the second page fails (#4491)', async () => {
  const fetchMock = await serveCircles((cursor) =>
    cursor === 'p2'
      ? { ok: false, status: 500, json: async () => ({ error: 'boom' }) }
      : circlePage(1, 100, 'p2'),
  );
  render(<OccasionEventAttendeesDialog open onClose={vi.fn()} event={event} />);

  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
  // Let the failure reach the dialog.
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
  typeCircle('Circle 1');
  expect(screen.queryByRole('option')).toBeNull();
  // Not known to be empty, so no claim that there are no circles.
  expect(screen.getByRole('combobox', { name: /circles/i })).toBeInTheDocument();
});

test('ignores circles that arrive late from an earlier opening (#4491)', async () => {
  let release!: () => void;
  const held = new Promise<void>((resolve) => {
    release = resolve;
  });
  let opening = 1;
  await serveCircles(async () => {
    if (opening === 1) {
      await held;
      return circlePage(1, 1);
    }
    return circlePage(2, 2);
  });
  const props = { onClose: vi.fn(), event };
  const { rerender } = render(<OccasionEventAttendeesDialog open {...props} />);
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(1));
  rerender(<OccasionEventAttendeesDialog open={false} {...props} />);
  opening = 2;
  rerender(<OccasionEventAttendeesDialog open {...props} />);
  await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));

  await act(async () => {
    release();
    await held;
    await new Promise((resolve) => setTimeout(resolve, 0));
  });

  typeCircle('Circle');
  expect(await screen.findByRole('option', { name: 'Circle 2' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Circle 1' })).toBeNull();
});
