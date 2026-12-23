import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { getContactNotes, getUnassignedNotes, type Note, type NotesResponse } from '../api/notes';
import i18n from '../i18n/config';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { useNotes } from './useNotes';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.restoreAllMocks();
});

vi.mock('../api/notes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/notes')>();
  return { ...actual, getContactNotes: vi.fn(), getUnassignedNotes: vi.fn() };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(getContactNotes).mockReset();
  vi.mocked(getUnassignedNotes).mockReset();
});

const note: Note = {
  ID: 1,
  content: 'call mom',
  date: '2026-01-01',
  CreatedAt: '2026-01-01T00:00:00Z',
  UpdatedAt: '2026-01-01T00:00:00Z',
};

function unassignedResponse(overrides: Partial<NotesResponse> = {}): NotesResponse {
  return { notes: [note], next_cursor: '', limit: 25, total: 1, ...overrides };
}

test('loads contact notes on mount', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getContactNotes).mockResolvedValue({ notes: [note] });

  const { result } = renderHook(() => useNotes(42));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getContactNotes).toHaveBeenCalledWith(42);
  expect(result.current.notes).toEqual([note]);
  expect(result.current.nextCursor).toBe('');
  expect(result.current.total).toBe(1);
  expect(result.current.limit).toBe(1);
  expect(result.current.error).toBeNull();
});

test('loads unassigned notes with the requested params', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes).mockResolvedValue(
    unassignedResponse({ next_cursor: 'abc', total: 7 }),
  );

  const { result } = renderHook(() => useNotes(undefined, { limit: 50, search: 'mom' }));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getUnassignedNotes).toHaveBeenCalledWith({
    limit: 50,
    search: 'mom',
    fromDate: undefined,
    toDate: undefined,
  });
  expect(result.current.notes).toEqual([note]);
  expect(result.current.nextCursor).toBe('abc');
  expect(result.current.total).toBe(7);
  expect(result.current.limit).toBe(25);
});

test('normalizes a bare array response for contact notes', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getContactNotes).mockResolvedValue([note] as unknown as NotesResponse);

  const { result } = renderHook(() => useNotes('a-uid'));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.notes).toEqual([note]);
});

test('treats an object contact-notes response without a notes key as empty', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getContactNotes).mockResolvedValue({} as NotesResponse);

  const { result } = renderHook(() => useNotes(3));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.notes).toEqual([]);
  expect(result.current.total).toBe(0);
  expect(result.current.limit).toBe(25);
});

test('falls back to defaults when an unassigned response omits every optional key', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes).mockResolvedValue({} as NotesResponse);

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.notes).toEqual([]);
  expect(result.current.nextCursor).toBe('');
  expect(result.current.total).toBe(0);
  expect(result.current.limit).toBe(25);
});

test('falls back to empty lists and the param limit when the response has no notes', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getContactNotes).mockResolvedValue({ notes: [] });

  const { result } = renderHook(() => useNotes(7, { limit: 10 }));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.notes).toEqual([]);
  expect(result.current.total).toBe(0);
  expect(result.current.limit).toBe(10);
});

test('loadMore appends the next page and refreshes the cursor and total', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes)
    .mockResolvedValueOnce(unassignedResponse({ next_cursor: 'abc', total: 3 }))
    .mockResolvedValueOnce(
      unassignedResponse({ notes: [{ ...note, ID: 2 }], next_cursor: '', total: 3 }),
    );

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.notes).toHaveLength(1);

  await act(async () => {
    await result.current.loadMore();
  });

  expect(getUnassignedNotes).toHaveBeenLastCalledWith({
    cursor: 'abc',
    limit: undefined,
    search: undefined,
    fromDate: undefined,
    toDate: undefined,
  });
  expect(result.current.notes).toHaveLength(2);
  expect(result.current.nextCursor).toBe('');
  expect(result.current.total).toBe(3);
});

test('loadMore tolerates a page that omits notes and next_cursor', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes)
    .mockResolvedValueOnce(unassignedResponse({ next_cursor: 'abc' }))
    .mockResolvedValueOnce({} as NotesResponse);

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.loadMore();
  });

  expect(result.current.notes).toHaveLength(1);
  expect(result.current.nextCursor).toBe('');
  expect(result.current.total).toBe(1);
});

test('loadMore is a no-op when there is no next cursor', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes).mockResolvedValue(unassignedResponse({ next_cursor: '' }));

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.loadMore();
  });

  expect(getUnassignedNotes).toHaveBeenCalledTimes(1);
  expect(result.current.notes).toHaveLength(1);
});

test('sets an auth error when not authenticated', async () => {
  localStorage.clear();

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  // The guard's own text is developer English; the UI shows translated text (#2920).
  expect(result.current.error).toBe(i18n.t('common.unexpectedError'));
  expect(result.current.notes).toEqual([]);
  expect(getUnassignedNotes).not.toHaveBeenCalled();
});

test('sets an error when the first fetch fails', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes).mockRejectedValue(new UserFacingError('boom'));

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.error).toBe('boom');
  expect(result.current.notes).toEqual([]);
});

test('sets an error when loadMore fails', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes)
    .mockResolvedValueOnce(unassignedResponse({ next_cursor: 'abc' }))
    .mockRejectedValueOnce(new UserFacingError('paging failed'));

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.loadMore();
  });

  expect(result.current.error).toBe('paging failed');
  expect(result.current.notes).toHaveLength(1);
});

test('refetch re-runs the first-page load', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes).mockResolvedValue(unassignedResponse());

  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.refetch();
  });

  expect(getUnassignedNotes).toHaveBeenCalledTimes(2);
  expect(result.current.error).toBeNull();
});

// --- behavior pins (issue #1662) ---

function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function signIn() {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
}

test('starts empty with the requested page size before the first response lands', () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockReturnValue(new Promise(() => {}));
  const plain = renderHook(() => useNotes());
  expect(plain.result.current.notes).toEqual([]);
  expect(plain.result.current.nextCursor).toBe('');
  expect(plain.result.current.total).toBe(0);
  expect(plain.result.current.limit).toBe(25);
  expect(plain.result.current.error).toBeNull();
  const sized = renderHook(() => useNotes(undefined, { limit: 7 }));
  expect(sized.result.current.limit).toBe(7);
});

test('a contact-scoped list sizes the page from its rows and reports their count as the total', async () => {
  signIn();
  vi.mocked(getContactNotes).mockResolvedValue({ notes: [note, { ...note, ID: 2 }] });
  const { result } = renderHook(() => useNotes(42, { limit: 9 }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.limit).toBe(2);
  expect(result.current.total).toBe(2);
  expect(result.current.nextCursor).toBe('');

  vi.mocked(getContactNotes).mockResolvedValue({ notes: [] });
  const empty = renderHook(() => useNotes(42, { limit: 9 }));
  await waitFor(() => expect(empty.result.current.loading).toBe(false));
  expect(empty.result.current.limit).toBe(9);

  const bare = renderHook(() => useNotes(42));
  await waitFor(() => expect(bare.result.current.loading).toBe(false));
  expect(bare.result.current.limit).toBe(25);
});

test('the unassigned list prefers the server limit, and keeps a total of zero', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValue(
    unassignedResponse({ notes: [], total: 0, limit: 40 }),
  );
  const { result } = renderHook(() => useNotes(undefined, { limit: 10 }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.limit).toBe(40);
  expect(result.current.total).toBe(0);
});

test('reports loading while in flight, and a refetch clears an earlier error', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockRejectedValueOnce(new UserFacingError('boom'));
  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.error).toBe('boom'));
  expect(console.error).toHaveBeenCalledWith('[fetching notes] Error:', expect.anything());

  const d = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes).mockReturnValueOnce(d.promise);
  act(() => {
    void result.current.refetch();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  expect(result.current.error).toBeNull();
  await act(async () => {
    d.resolve(unassignedResponse());
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
});

test('loadMore reports loading, keeps the total when the page omits it, and logs failures by operation', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValueOnce(
    unassignedResponse({ next_cursor: 'c1', total: 5 }),
  );
  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.nextCursor).toBe('c1'));

  const d = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes).mockReturnValueOnce(d.promise);
  act(() => {
    void result.current.loadMore();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  await act(async () => {
    d.resolve({ notes: [{ ...note, ID: 2 }], next_cursor: 'c2' } as NotesResponse);
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.total).toBe(5);
  expect(result.current.nextCursor).toBe('c2');

  vi.mocked(getUnassignedNotes).mockRejectedValueOnce(new UserFacingError('later'));
  await act(async () => {
    await result.current.loadMore();
  });
  expect(result.current.error).toBe('later');
  expect(console.error).toHaveBeenCalledWith('[loading more notes] Error:', expect.anything());

  vi.mocked(getUnassignedNotes).mockResolvedValueOnce(
    unassignedResponse({ next_cursor: '', total: 0 }),
  );
  await act(async () => {
    await result.current.loadMore();
  });
  expect(result.current.error).toBeNull();
  expect(result.current.total).toBe(0);
});

test('refetches when the contact or a filter changes', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValue(unassignedResponse());
  vi.mocked(getContactNotes).mockResolvedValue({ notes: [note] });
  const { result, rerender } = renderHook(
    ({ id, q }: { id?: number; q?: string }) => useNotes(id, { search: q }),
    { initialProps: {} as { id?: number; q?: string } },
  );
  await waitFor(() => expect(result.current.loading).toBe(false));
  rerender({ q: 'lunch' });
  await waitFor(() =>
    expect(getUnassignedNotes).toHaveBeenLastCalledWith(
      expect.objectContaining({ search: 'lunch' }),
    ),
  );
  rerender({ id: 42, q: 'lunch' });
  await waitFor(() => expect(getContactNotes).toHaveBeenCalledWith(42));
});

test('moving from the unassigned list to a contact drops the stale server total', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValue(unassignedResponse({ total: 7 }));
  vi.mocked(getContactNotes).mockResolvedValue({ notes: [note] });
  const { result, rerender } = renderHook(({ id }: { id?: number }) => useNotes(id), {
    initialProps: {} as { id?: number },
  });
  await waitFor(() => expect(result.current.total).toBe(7));
  rerender({ id: 42 });
  await waitFor(() => expect(getContactNotes).toHaveBeenCalled());
  await waitFor(() => expect(result.current.total).toBe(1));
});

// --- stale-response guard (issue #2061) ---

test('an older success settling after a newer one does not clobber notes, total, or loading', async () => {
  signIn();
  const older = deferred<NotesResponse>();
  const newer = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes)
    .mockReturnValueOnce(older.promise)
    .mockReturnValueOnce(newer.promise);
  const { result, rerender } = renderHook(
    ({ q }: { q: string }) => useNotes(undefined, { search: q }),
    {
      initialProps: { q: 'a' },
    },
  );
  rerender({ q: 'ab' });
  await waitFor(() => expect(getUnassignedNotes).toHaveBeenCalledTimes(2));

  await act(async () => {
    newer.resolve(unassignedResponse({ notes: [{ ...note, ID: 2 }], total: 2 }));
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  await act(async () => {
    older.resolve(unassignedResponse({ notes: [{ ...note, ID: 9 }], total: 99 }));
  });

  expect(result.current.notes.map((n) => n.ID)).toEqual([2]);
  expect(result.current.total).toBe(2);
  expect(result.current.loading).toBe(false);
});

test('an older failure settling after a newer success does not set an error', async () => {
  signIn();
  const older = deferred<NotesResponse>();
  const newer = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes)
    .mockReturnValueOnce(older.promise)
    .mockReturnValueOnce(newer.promise);
  const { result, rerender } = renderHook(
    ({ q }: { q: string }) => useNotes(undefined, { search: q }),
    {
      initialProps: { q: 'a' },
    },
  );
  rerender({ q: 'ab' });
  await waitFor(() => expect(getUnassignedNotes).toHaveBeenCalledTimes(2));

  await act(async () => {
    newer.resolve(unassignedResponse());
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  await act(async () => {
    older.reject(new Error('stale failure'));
  });

  expect(result.current.error).toBeNull();
  expect(result.current.notes).toHaveLength(1);
  expect(result.current.loading).toBe(false);
});

test('a stale failure does not clear loading for the in-flight newer request', async () => {
  signIn();
  const older = deferred<NotesResponse>();
  const newer = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes)
    .mockReturnValueOnce(older.promise)
    .mockReturnValueOnce(newer.promise);
  const { result, rerender } = renderHook(
    ({ q }: { q: string }) => useNotes(undefined, { search: q }),
    {
      initialProps: { q: 'a' },
    },
  );
  rerender({ q: 'ab' });
  await waitFor(() => expect(getUnassignedNotes).toHaveBeenCalledTimes(2));

  await act(async () => {
    older.reject(new Error('stale failure'));
  });
  expect(result.current.loading).toBe(true);
  expect(result.current.error).toBeNull();
});

test('a loadMore page settling after a refetch is dropped', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValueOnce(
    unassignedResponse({ next_cursor: 'c1', total: 5 }),
  );
  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.nextCursor).toBe('c1'));

  const page = deferred<NotesResponse>();
  const fresh = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes)
    .mockReturnValueOnce(page.promise)
    .mockReturnValueOnce(fresh.promise);
  act(() => {
    void result.current.loadMore();
  });
  act(() => {
    void result.current.refetch();
  });
  await act(async () => {
    fresh.resolve(unassignedResponse({ notes: [{ ...note, ID: 3 }], total: 1 }));
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  await act(async () => {
    page.resolve(unassignedResponse({ notes: [{ ...note, ID: 4 }], next_cursor: 'c2', total: 6 }));
  });

  expect(result.current.notes.map((n) => n.ID)).toEqual([3]);
  expect(result.current.nextCursor).toBe('');
  expect(result.current.total).toBe(1);
});

test('an older contact-scoped response settling after a newer one is dropped', async () => {
  signIn();
  const older = deferred<{ notes: Note[] }>();
  const newer = deferred<{ notes: Note[] }>();
  vi.mocked(getContactNotes).mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise);

  const { result } = renderHook(() => useNotes(42));
  act(() => {
    void result.current.refetch();
  });
  await act(async () => {
    newer.resolve({ notes: [{ ...note, ID: 2 }] });
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  await act(async () => {
    older.resolve({
      notes: [
        { ...note, ID: 9 },
        { ...note, ID: 10 },
      ],
    });
  });

  expect(result.current.notes.map((n) => n.ID)).toEqual([2]);
  expect(result.current.limit).toBe(1);
});

test('a loadMore failure settling after a refetch does not set an error', async () => {
  signIn();
  vi.mocked(getUnassignedNotes).mockResolvedValueOnce(
    unassignedResponse({ next_cursor: 'c1', total: 5 }),
  );
  const { result } = renderHook(() => useNotes());
  await waitFor(() => expect(result.current.nextCursor).toBe('c1'));

  const page = deferred<NotesResponse>();
  const fresh = deferred<NotesResponse>();
  vi.mocked(getUnassignedNotes)
    .mockReturnValueOnce(page.promise)
    .mockReturnValueOnce(fresh.promise);
  act(() => {
    void result.current.loadMore();
  });
  act(() => {
    void result.current.refetch();
  });
  await act(async () => {
    fresh.resolve(unassignedResponse({ notes: [{ ...note, ID: 3 }], total: 1 }));
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  await act(async () => {
    page.reject(new Error('stale page failure'));
  });

  expect(result.current.error).toBeNull();
  expect(result.current.notes.map((n) => n.ID)).toEqual([3]);
});

// #2744: the cursor is sort-specific (a date cursor is a 400 for the default order), so the
// page's sort must ride on the first request and on every Load more.
test('passes sort on the first page and on loadMore so the cursor stays valid', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getUnassignedNotes)
    .mockResolvedValueOnce(unassignedResponse({ next_cursor: 'date:abc' }))
    .mockResolvedValueOnce(unassignedResponse({ next_cursor: '' }));

  const { result } = renderHook(() => useNotes(undefined, { sort: 'date' }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(getUnassignedNotes).toHaveBeenLastCalledWith(expect.objectContaining({ sort: 'date' }));

  await act(async () => {
    await result.current.loadMore();
  });
  expect(getUnassignedNotes).toHaveBeenLastCalledWith(
    expect.objectContaining({ cursor: 'date:abc', sort: 'date' }),
  );
});
