import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { type ContactCounts, getContactCounts } from '../api/contacts';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { useContactCounts } from './useContactCounts';

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.restoreAllMocks();
});

vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, getContactCounts: vi.fn() };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(getContactCounts).mockReset();
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
});

const counts = (all: number): ContactCounts => ({
  all,
  favorites: 1,
  has_contact_info: 2,
});

function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (e: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

test('loads counts for the search/circle/archive scope', async () => {
  vi.mocked(getContactCounts).mockResolvedValue(counts(3));
  const { result } = renderHook(() =>
    useContactCounts({ search: 'ann', circle: 'Friends', includeArchived: true }),
  );
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.counts).toEqual(counts(3));
  expect(getContactCounts).toHaveBeenCalledWith({
    search: 'ann',
    circle: 'Friends',
    includeArchived: true,
  });
});

test('a stale response cannot overwrite a newer search', async () => {
  const first = deferred<ContactCounts>();
  const second = deferred<ContactCounts>();
  vi.mocked(getContactCounts)
    .mockReturnValueOnce(first.promise)
    .mockReturnValueOnce(second.promise);

  const { result, rerender } = renderHook(({ search }) => useContactCounts({ search }), {
    initialProps: { search: 'a' },
  });
  rerender({ search: 'ab' });

  await act(async () => {
    second.resolve(counts(2));
  });
  await waitFor(() => expect(result.current.counts?.all).toBe(2));

  // The older request lands last; its write must be dropped.
  await act(async () => {
    first.resolve(counts(99));
  });
  expect(result.current.counts?.all).toBe(2);
});

test('an error hides the numbers instead of keeping stale ones', async () => {
  vi.mocked(getContactCounts)
    .mockResolvedValueOnce(counts(5))
    .mockRejectedValueOnce(new UserFacingError('Counts unavailable'));

  const { result, rerender } = renderHook(({ search }) => useContactCounts({ search }), {
    initialProps: { search: '' },
  });
  await waitFor(() => expect(result.current.counts?.all).toBe(5));

  rerender({ search: 'a' });
  await waitFor(() => expect(result.current.error).not.toBeNull());
  expect(result.current.counts).toBeUndefined();
});
