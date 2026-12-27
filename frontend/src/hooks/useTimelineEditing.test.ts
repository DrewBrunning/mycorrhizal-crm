import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { type Activity, deleteActivity, updateActivity } from '../api/activities';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import '../i18n/config';
import { ApiError } from '../api/client';
import { getAllContacts } from '../api/contacts';
import { deleteNote, type Note, updateNote } from '../api/notes';
import { UserFacingError } from '../utils/userFacingError';
import { useTimelineEditing } from './useTimelineEditing';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, getAllContacts: vi.fn() };
});

vi.mock('../api/notes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/notes')>();
  return { ...actual, updateNote: vi.fn(), deleteNote: vi.fn() };
});

vi.mock('../api/activities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/activities')>();
  return { ...actual, updateActivity: vi.fn(), deleteActivity: vi.fn() };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(getAllContacts).mockReset();
  vi.mocked(updateNote).mockReset();
  vi.mocked(deleteNote).mockReset();
  vi.mocked(updateActivity).mockReset();
  vi.mocked(deleteActivity).mockReset();
});

const note: Note = {
  ID: 1,
  revision: 4,
  content: 'hello',
  date: '2026-08-12T10:00:00Z',
  contact_id: 42,
  CreatedAt: '2026-08-12T10:00:00Z',
  UpdatedAt: '2026-08-12T10:00:00Z',
};

const contact = { ID: 5, firstname: 'Alice', lastname: 'A' };

const activity: Activity = {
  ID: 2,
  revision: 6,
  title: 'coffee',
  description: 'debrief',
  location: 'cafe',
  date: '2026-08-12T10:00:00Z',
  CreatedAt: '2026-08-12T10:00:00Z',
  UpdatedAt: '2026-08-12T10:00:00Z',
  contacts: [contact],
};

test('starts editing a note with its content, date and current contact', async () => {
  const { result } = renderHook(() =>
    useTimelineEditing(42, vi.fn(), undefined, undefined, 'Alice A'),
  );

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });

  expect(result.current.editingTimelineItem).toEqual({ type: 'note', id: 1, revision: 4 });
  expect(result.current.editTimelineValues).toEqual({
    noteContent: 'hello',
    noteDate: '2026-08-12',
    noteContactId: 42,
    noteContactName: 'Alice A',
  });
  expect(getAllContacts).not.toHaveBeenCalled();
});

test('starts editing an activity and fetches contacts for the autocomplete', async () => {
  vi.mocked(getAllContacts).mockResolvedValue([contact]);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });

  expect(getAllContacts).toHaveBeenCalledWith({ limit: 1000 });
  expect(result.current.allContacts).toEqual([contact]);
  expect(result.current.editingTimelineItem).toEqual({ type: 'activity', id: 2, revision: 6 });
  expect(result.current.editTimelineValues).toEqual({
    activityTitle: 'coffee',
    activityDescription: 'debrief',
    activityLocation: 'cafe',
    activityDate: '2026-08-12',
    activityEndDate: '',
    activityContacts: [contact],
  });
});

test('does not re-fetch contacts once loaded', async () => {
  vi.mocked(getAllContacts).mockResolvedValue([contact]);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });
  act(() => result.current.handleCancelEditTimelineItem());
  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });

  expect(getAllContacts).toHaveBeenCalledTimes(1);
});

test('handleCancelEditTimelineItem resets the editor', async () => {
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  act(() => result.current.handleCancelEditTimelineItem());

  expect(result.current.editingTimelineItem).toBeNull();
  expect(result.current.editTimelineValues).toEqual({});
});

test('handleUpdateNote saves, refreshes and resets', async () => {
  vi.mocked(updateNote).mockResolvedValue({ ...note, content: 'updated' });
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(updateNote).toHaveBeenCalledWith(
    1,
    {
      content: 'hello',
      date: new Date('2026-08-12').toISOString(),
      contact_id: 42,
    },
    4,
  );
  expect(onRefresh).toHaveBeenCalledTimes(1);
  expect(result.current.editingTimelineItem).toBeNull();
  expect(result.current.editTimelineValues).toEqual({});
});

test('starts editing a note assigned to another contact with that contact id', async () => {
  const { result } = renderHook(() =>
    useTimelineEditing(42, vi.fn(), undefined, undefined, 'Alice A'),
  );

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', { ...note, contact_id: 99 });
  });

  expect(result.current.editTimelineValues).toEqual({
    noteContent: 'hello',
    noteDate: '2026-08-12',
    noteContactId: 99,
    noteContactName: 'Alice A',
  });
});

test('a note without a contact id falls back to the page contact', async () => {
  const { result } = renderHook(() =>
    useTimelineEditing(42, vi.fn(), undefined, undefined, 'Alice A'),
  );

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', { ...note, contact_id: undefined });
  });

  expect(result.current.editTimelineValues).toEqual({
    noteContent: 'hello',
    noteDate: '2026-08-12',
    noteContactId: 42,
    noteContactName: 'Alice A',
  });
});

test('a note explicitly unassigned opens with no contact or contact name', async () => {
  const { result } = renderHook(() =>
    useTimelineEditing(42, vi.fn(), undefined, undefined, 'Alice A'),
  );

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', { ...note, contact_id: null });
  });

  expect(result.current.editTimelineValues.noteContactId).toBeUndefined();
  expect(result.current.editTimelineValues.noteContactName).toBeUndefined();
});

test('saving a reassigned note sends the chosen contact id', async () => {
  vi.mocked(updateNote).mockResolvedValue(note);
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  act(() => {
    result.current.setEditTimelineValues({
      ...result.current.editTimelineValues,
      noteContactId: 99,
      noteContactName: 'Other Contact',
    });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(updateNote).toHaveBeenCalledWith(
    1,
    {
      content: 'hello',
      date: new Date('2026-08-12').toISOString(),
      contact_id: 99,
    },
    4,
  );
  expect(onRefresh).toHaveBeenCalledTimes(1);
});

test('saving a note with the assigned contact cleared sends null', async () => {
  vi.mocked(updateNote).mockResolvedValue(note);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  act(() => {
    result.current.setEditTimelineValues({
      ...result.current.editTimelineValues,
      noteContactId: undefined,
      noteContactName: undefined,
    });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(updateNote).toHaveBeenCalledWith(1, expect.objectContaining({ contact_id: null }), 4);
});

test('handleUpdateNote sends empty content when the editor has none', async () => {
  vi.mocked(updateNote).mockResolvedValue(note);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));

  act(() => {
    result.current.setEditTimelineValues({ noteContactId: 42 });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(updateNote).toHaveBeenCalledWith(
    1,
    expect.objectContaining({ content: '', contact_id: 42 }),
    undefined,
  );
});

test('handleUpdateNote sends empty content and keeps editing when the server rejects it', async () => {
  vi.mocked(updateNote).mockRejectedValue(new UserFacingError('content required'));
  const showError = vi.fn();
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh, { showError }));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', { ...note, content: '' });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(updateNote).toHaveBeenCalledWith(
    1,
    {
      content: '',
      date: new Date('2026-08-12').toISOString(),
      contact_id: 42,
    },
    4,
  );
  expect(showError).toHaveBeenCalledWith('content required');
  expect(onRefresh).not.toHaveBeenCalled();
  expect(result.current.editingTimelineItem).not.toBeNull();
});

test('handleUpdateActivity saves, refreshes and resets', async () => {
  vi.mocked(updateActivity).mockResolvedValue(activity);
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });
  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });

  expect(updateActivity).toHaveBeenCalledWith(
    2,
    {
      title: 'coffee',
      description: 'debrief',
      location: 'cafe',
      date: new Date('2026-08-12').toISOString(),
      end_date: null,
      contact_ids: [5],
    },
    6,
  );
  expect(onRefresh).toHaveBeenCalledTimes(1);
  expect(result.current.editingTimelineItem).toBeNull();
  expect(result.current.editTimelineValues).toEqual({});
});

test('handleUpdateActivity is a no-op with an empty title', async () => {
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });

  expect(updateActivity).not.toHaveBeenCalled();
  expect(onRefresh).not.toHaveBeenCalled();
});

test('handleDeleteNote deletes, refreshes and resets', async () => {
  vi.mocked(deleteNote).mockResolvedValue(undefined);
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  await act(async () => {
    await result.current.handleDeleteNote(1);
  });

  expect(deleteNote).toHaveBeenCalledWith(1, 4);
  expect(onRefresh).toHaveBeenCalledTimes(1);
  expect(result.current.editingTimelineItem).toBeNull();
});

test('handleDeleteActivity deletes, refreshes and resets', async () => {
  vi.mocked(deleteActivity).mockResolvedValue(undefined);
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });
  await act(async () => {
    await result.current.handleDeleteActivity(2);
  });

  expect(deleteActivity).toHaveBeenCalledWith(2, 6);
  expect(onRefresh).toHaveBeenCalledTimes(1);
  expect(result.current.editingTimelineItem).toBeNull();
});

test('update errors notify through the notifier but keep the editor open', async () => {
  vi.mocked(updateNote).mockRejectedValue(new UserFacingError('boom'));
  const showError = vi.fn();
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh, { showError }));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });

  expect(showError).toHaveBeenCalledWith('boom');
  expect(onRefresh).not.toHaveBeenCalled();
  expect(result.current.editingTimelineItem).toEqual({ type: 'note', id: 1, revision: 4 });
});

test('contact autocomplete fetch failures are swallowed', async () => {
  vi.mocked(getAllContacts).mockRejectedValue(new UserFacingError('boom'));
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });

  expect(result.current.allContacts).toEqual([]);
  expect(result.current.editTimelineValues.activityTitle).toBe('coffee');
});

// --- behavior pins (issue #1662) ---

test('starts with no editor open and nothing preloaded', () => {
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));
  expect(result.current.editingTimelineItem).toBeNull();
  expect(result.current.editTimelineValues).toEqual({});
  expect(result.current.allContacts).toEqual([]);
});

test('a note with no content or date opens with empty strings', async () => {
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', {
      ...note,
      content: undefined,
      date: undefined,
    } as unknown as Note);
  });
  expect(result.current.editTimelineValues).toEqual({
    noteContent: '',
    noteDate: '',
    noteContactId: 42,
  });
});

test('an activity with only a title opens with empty optional fields and no contacts', async () => {
  vi.mocked(getAllContacts).mockResolvedValue([]);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', {
      ID: 9,
      title: undefined,
    } as unknown as Activity);
  });
  expect(result.current.editTimelineValues).toEqual({
    activityTitle: '',
    activityDescription: '',
    activityLocation: '',
    activityDate: '',
    activityEndDate: '',
    activityContacts: [],
  });
});

test('the autocomplete fetch asks for up to 1000 contacts, tolerates an empty answer, and logs a failure', async () => {
  vi.mocked(getAllContacts).mockResolvedValueOnce(null as never);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn()));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });
  expect(getAllContacts).toHaveBeenCalledWith({ limit: 1000 });
  expect(result.current.allContacts).toEqual([]);

  vi.mocked(getAllContacts).mockRejectedValueOnce(new UserFacingError('offline'));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', activity);
  });
  expect(console.error).toHaveBeenCalledWith(
    '[fetching contacts for autocomplete] Error:',
    expect.anything(),
  );
});

test('blank activity title is not saved while empty note content reaches the server', async () => {
  vi.mocked(updateNote).mockResolvedValue(note);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));
  await act(async () => {
    result.current.setEditTimelineValues({ noteContent: '   ', activityTitle: '  \t' });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
    await result.current.handleUpdateActivity(2);
  });
  expect(updateNote).toHaveBeenCalledWith(
    1,
    expect.objectContaining({ content: '   ' }),
    undefined,
  );
  expect(updateActivity).not.toHaveBeenCalled();
});

test('a note saved without a date is stamped with the current time', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-09-01T12:00:00Z'));
  vi.mocked(updateNote).mockResolvedValue(note);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));
  await act(async () => {
    result.current.setEditTimelineValues({ noteContent: 'hi', noteContactId: 42 });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });
  vi.useRealTimers();
  expect(updateNote).toHaveBeenCalledWith(
    1,
    {
      content: 'hi',
      date: '2026-09-01T12:00:00.000Z',
      contact_id: 42,
    },
    undefined,
  );
});

test('an activity save sends every field and the contact ids', async () => {
  vi.mocked(updateActivity).mockResolvedValue(activity);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));
  await act(async () => {
    result.current.setEditTimelineValues({
      activityTitle: 'lunch',
      activityDescription: 'tacos',
      activityLocation: 'truck',
      activityDate: '2026-08-20',
      activityContacts: [
        { ID: 5, firstname: 'A', lastname: 'A' },
        { ID: 6, firstname: 'B', lastname: 'B' },
      ],
    });
  });
  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });
  expect(updateActivity).toHaveBeenCalledWith(
    2,
    {
      title: 'lunch',
      description: 'tacos',
      location: 'truck',
      date: new Date('2026-08-20').toISOString(),
      end_date: null,
      contact_ids: [5, 6],
    },
    undefined,
  );
});

test('an activity saved with only a title defaults description, location, date and contacts', async () => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date('2026-09-01T12:00:00Z'));
  vi.mocked(updateActivity).mockResolvedValue(activity);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));
  await act(async () => {
    result.current.setEditTimelineValues({ activityTitle: 'solo' });
  });
  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });
  vi.useRealTimers();
  expect(updateActivity).toHaveBeenCalledWith(
    2,
    {
      title: 'solo',
      description: '',
      location: '',
      date: '2026-09-01T12:00:00.000Z',
      end_date: null,
      contact_ids: [],
    },
    undefined,
  );
});

test('each failing operation notifies, logs its own label, skips the refresh and keeps the editor open', async () => {
  vi.mocked(updateNote).mockRejectedValue(new UserFacingError('un'));
  vi.mocked(updateActivity).mockRejectedValue(new UserFacingError('ua'));
  vi.mocked(deleteNote).mockRejectedValue(new UserFacingError('dn'));
  vi.mocked(deleteActivity).mockRejectedValue(new UserFacingError('da'));
  const showError = vi.fn();
  const onRefresh = vi.fn().mockResolvedValue(undefined);
  const { result } = renderHook(() => useTimelineEditing(42, onRefresh, { showError }));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', note);
  });
  await act(async () => {
    result.current.setEditTimelineValues({ noteContent: 'x', activityTitle: 'y' });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
    await result.current.handleUpdateActivity(2);
    await result.current.handleDeleteNote(1);
    await result.current.handleDeleteActivity(2);
  });
  expect(showError.mock.calls.map((c) => c[0])).toEqual(['un', 'ua', 'dn', 'da']);
  for (const op of ['updating note', 'updating activity', 'deleting note', 'deleting activity']) {
    expect(console.error).toHaveBeenCalledWith(`[${op}] Error:`, expect.anything());
  }
  expect(onRefresh).not.toHaveBeenCalled();
  expect(result.current.editingTimelineItem).toEqual({ type: 'note', id: 1, revision: 4 });
});

// ADR 0008: a 412 on a timeline write calls onConflict instead of the generic
// notifier, and leaves the edit open ("keep editing").
const stale = () => new ApiError('stale', 'PRECONDITION_FAILED', 412);

test.each([
  ['note update', 'note', note, () => vi.mocked(updateNote), 'handleUpdateNote', 1],
  [
    'activity update',
    'activity',
    activity,
    () => vi.mocked(updateActivity),
    'handleUpdateActivity',
    2,
  ],
  ['note delete', 'note', note, () => vi.mocked(deleteNote), 'handleDeleteNote', 1],
  [
    'activity delete',
    'activity',
    activity,
    () => vi.mocked(deleteActivity),
    'handleDeleteActivity',
    2,
  ],
] as const)(
  '%s answered 412 calls onConflict and keeps the editor open',
  async (_n, type, item, api, handler, id) => {
    api().mockRejectedValue(stale());
    const onRefresh = vi.fn().mockResolvedValue(undefined);
    const onConflict = vi.fn();
    const showError = vi.fn();
    const { result } = renderHook(() =>
      useTimelineEditing(42, onRefresh, { showError }, onConflict),
    );

    await act(async () => {
      await result.current.handleStartEditTimelineItem(type, item);
    });
    await act(async () => {
      await result.current[handler](id);
    });

    expect(onConflict).toHaveBeenCalledTimes(1);
    expect(showError).not.toHaveBeenCalled();
    expect(onRefresh).not.toHaveBeenCalled();
    expect(result.current.editingTimelineItem).not.toBeNull();
  },
);

const failing = [
  ['note update', 'note', note, () => vi.mocked(updateNote), 'handleUpdateNote', 1],
  [
    'activity update',
    'activity',
    activity,
    () => vi.mocked(updateActivity),
    'handleUpdateActivity',
    2,
  ],
  ['note delete', 'note', note, () => vi.mocked(deleteNote), 'handleDeleteNote', 1],
  [
    'activity delete',
    'activity',
    activity,
    () => vi.mocked(deleteActivity),
    'handleDeleteActivity',
    2,
  ],
] as const;

test.each(failing)(
  '%s answered with a non-412 error goes to the notifier, not onConflict',
  async (_n, type, item, api, handler, id) => {
    api().mockRejectedValue(new ApiError('boom', 'INTERNAL', 500));
    const onConflict = vi.fn();
    const showError = vi.fn();
    const { result } = renderHook(() =>
      useTimelineEditing(42, vi.fn().mockResolvedValue(undefined), { showError }, onConflict),
    );

    await act(async () => {
      await result.current.handleStartEditTimelineItem(type, item);
    });
    await act(async () => {
      await result.current[handler](id);
    });

    expect(onConflict).not.toHaveBeenCalled();
    expect(showError).toHaveBeenCalledTimes(1);
  },
);

test.each(failing)(
  '%s answered 412 with no onConflict handler falls back to the notifier',
  async (_n, type, item, api, handler, id) => {
    api().mockRejectedValue(stale());
    const showError = vi.fn();
    const { result } = renderHook(() =>
      useTimelineEditing(42, vi.fn().mockResolvedValue(undefined), { showError }),
    );

    await act(async () => {
      await result.current.handleStartEditTimelineItem(type, item);
    });
    await act(async () => {
      await result.current[handler](id);
    });

    expect(showError).toHaveBeenCalledTimes(1);
  },
);

test('saving blank fields falls back to empty strings, no contacts and a current date', async () => {
  vi.mocked(getAllContacts).mockResolvedValue([]);
  vi.mocked(updateNote).mockResolvedValue(note);
  vi.mocked(updateActivity).mockResolvedValue(activity);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));

  await act(async () => {
    await result.current.handleStartEditTimelineItem('note', {
      ...note,
      date: '',
    });
  });
  await act(async () => {
    await result.current.handleUpdateNote(1);
  });
  expect(updateNote).toHaveBeenCalledWith(
    1,
    { content: 'hello', date: expect.any(String), contact_id: 42 },
    4,
  );

  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', {
      ...activity,
      description: '',
      location: '',
      date: '',
    });
  });
  act(() => {
    result.current.setEditTimelineValues({ activityTitle: 'coffee' });
  });
  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });
  expect(updateActivity).toHaveBeenCalledWith(
    2,
    {
      title: 'coffee',
      description: '',
      location: '',
      date: expect.any(String),
      end_date: null,
      contact_ids: [],
    },
    6,
  );
});

// Issue #2006: the editor carries an activity's end date and sends it back.
test('starting to edit a ranged activity loads its end day, and saving sends the end instant', async () => {
  vi.mocked(getAllContacts).mockResolvedValue([contact]);
  vi.mocked(updateActivity).mockResolvedValue(activity);
  const { result } = renderHook(() => useTimelineEditing(42, vi.fn().mockResolvedValue(undefined)));
  await act(async () => {
    await result.current.handleStartEditTimelineItem('activity', {
      ...activity,
      date: '2026-05-12T00:00:00Z',
      end_date: '2026-05-15T00:00:00Z',
    });
  });
  expect(result.current.editTimelineValues.activityEndDate).toBe('2026-05-15');

  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });
  expect(updateActivity).toHaveBeenCalledWith(
    2,
    expect.objectContaining({
      date: '2026-05-12T00:00:00.000Z',
      end_date: '2026-05-15T00:00:00.000Z',
    }),
    6,
  );
});

test("the server's end_date refusal is kept for the end field instead of a generic notice", async () => {
  const showError = vi.fn();
  vi.mocked(updateActivity).mockRejectedValue(
    new ApiError(
      'Invalid value for field end_date',
      'INVALID_INPUT',
      400,
      { field: 'end_date' },
      undefined,
      'activity_end_before_start',
    ),
  );
  const { result } = renderHook(() =>
    useTimelineEditing(42, vi.fn().mockResolvedValue(undefined), { showError }),
  );
  act(() => {
    result.current.setEditTimelineValues({ activityTitle: 'Trip', activityDate: '2026-05-12' });
  });
  await act(async () => {
    await result.current.handleUpdateActivity(2);
  });
  expect(result.current.endDateError).toBe('The end date cannot be before the start date');
  expect(showError).not.toHaveBeenCalled();
});
