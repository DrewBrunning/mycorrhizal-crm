import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import {
  type Circle,
  type CircleMember,
  createCircle,
  deleteCircle,
  listCircles,
  updateCircle,
} from '../api/circles';
import { ApiError } from '../api/client';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { useCircles } from './useCircles';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

vi.mock('../api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/circles')>();
  return {
    ...actual,
    listCircles: vi.fn(),
    createCircle: vi.fn(),
    updateCircle: vi.fn(),
    deleteCircle: vi.fn(),
  };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(listCircles).mockReset();
  vi.mocked(createCircle).mockReset();
  vi.mocked(updateCircle).mockReset();
  vi.mocked(deleteCircle).mockReset();
});

function circle(id: string, name: string): Circle {
  return {
    id,
    name,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
  };
}

function member(circleId: string, uid: string): CircleMember {
  return { id: 1, circle_id: circleId, member_vcard_uid: uid };
}

function emptyListResponse() {
  return { circles: [], total: 0, next_cursor: '', limit: 200 };
}

test('loads circles and members on mount', async () => {
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('c-1', 'Family')],
    members: [member('c-1', 'uid-1')],
    total: 1,
    next_cursor: '',
    limit: 200,
  });

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(listCircles).toHaveBeenCalledWith({ limit: 100, include_members: true });
  expect(result.current.circles).toHaveLength(1);
  expect(result.current.members).toHaveLength(1);
  expect(result.current.error).toBeNull();
});

test('refresh replaces circles and members', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('c-2', 'Work')],
    members: [member('c-2', 'uid-9')],
    total: 1,
    next_cursor: '',
    limit: 200,
  });

  await act(async () => {
    await result.current.refresh();
  });

  expect(result.current.circles.map((c) => c.id)).toEqual(['c-2']);
  expect(result.current.members).toHaveLength(1);
});

test('sets error when the fetch fails', async () => {
  vi.mocked(listCircles).mockRejectedValue(new UserFacingError('boom'));

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.error).toBe('boom');
  expect(result.current.circles).toEqual([]);
});

test('circleNamesByUid maps a contact uid to its circle names', async () => {
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('c-1', 'Family'), circle('c-2', 'Friends')],
    members: [member('c-1', 'uid-1'), member('c-2', 'uid-1'), member('c-1', 'uid-2')],
    total: 2,
    next_cursor: '',
    limit: 200,
  });

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.circleNamesByUid.get('uid-1')).toEqual(['Family', 'Friends']);
  expect(result.current.circleNamesByUid.get('uid-2')).toEqual(['Family']);
  expect(result.current.circleNamesByUid.get('uid-3')).toBeUndefined();
});

test('skips members whose circle row is missing', async () => {
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('c-1', 'Family')],
    members: [member('c-1', 'uid-1'), member('c-ghost', 'uid-2')],
    total: 1,
    next_cursor: '',
    limit: 200,
  });

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.circleNamesByUid.get('uid-1')).toEqual(['Family']);
  expect(result.current.circleNamesByUid.get('uid-2')).toBeUndefined();
});

test('handleCreate creates a circle and returns it', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  vi.mocked(createCircle).mockResolvedValue({ message: 'created', circle: circle('c-new', 'New') });

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  let created: Circle | undefined;
  await act(async () => {
    created = await result.current.handleCreate('New');
  });

  expect(createCircle).toHaveBeenCalledWith('New');
  expect(created).toEqual(circle('c-new', 'New'));
});

test('handleCreate surfaces a duplicate (409) error to the notifier', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  const duplicate = new ApiError('Circle already exists', 'ALREADY_EXISTS', 409);
  vi.mocked(createCircle).mockRejectedValue(duplicate);
  const notifier = { showError: vi.fn() };

  const { result } = renderHook(() => useCircles(notifier));
  await waitFor(() => expect(result.current.loading).toBe(false));

  await expect(
    act(async () => {
      await result.current.handleCreate('Duplicate');
    }),
  ).rejects.toThrow('Circle already exists');

  expect(notifier.showError).toHaveBeenCalledWith('Circle already exists');
});

test('handleUpdate renames the circle and refreshes the list', async () => {
  vi.mocked(listCircles)
    .mockResolvedValueOnce({
      circles: [circle('c-1', 'Old')],
      total: 1,
      next_cursor: '',
      limit: 200,
    })
    .mockResolvedValueOnce({
      circles: [circle('c-1', 'Renamed')],
      total: 1,
      next_cursor: '',
      limit: 200,
    });
  vi.mocked(updateCircle).mockResolvedValue(circle('c-1', 'Renamed'));

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.circles[0].name).toBe('Old');

  await act(async () => {
    await result.current.handleUpdate('c-1', 'Renamed');
  });

  expect(updateCircle).toHaveBeenCalledWith('c-1', 'Renamed');
  expect(listCircles).toHaveBeenCalledTimes(2);
  expect(result.current.circles[0].name).toBe('Renamed');
});

test('handleDelete removes the circle and refreshes the list', async () => {
  vi.mocked(listCircles)
    .mockResolvedValueOnce({
      circles: [circle('c-1', 'Gone'), circle('c-2', 'Stays')],
      total: 2,
      next_cursor: '',
      limit: 200,
    })
    .mockResolvedValueOnce({
      circles: [circle('c-2', 'Stays')],
      total: 1,
      next_cursor: '',
      limit: 200,
    });
  vi.mocked(deleteCircle).mockResolvedValue(undefined);

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.circles).toHaveLength(2);

  await act(async () => {
    await result.current.handleDelete('c-1');
  });

  expect(deleteCircle).toHaveBeenCalledWith('c-1');
  expect(listCircles).toHaveBeenCalledTimes(2);
  expect(result.current.circles.map((c) => c.id)).toEqual(['c-2']);
});

test('handleDelete rethrows and notifies on failure', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  vi.mocked(deleteCircle).mockRejectedValue(new UserFacingError('delete failed'));
  const notifier = { showError: vi.fn() };

  const { result } = renderHook(() => useCircles(notifier));
  await waitFor(() => expect(result.current.loading).toBe(false));

  await expect(
    act(async () => {
      await result.current.handleDelete('c-1');
    }),
  ).rejects.toThrow('delete failed');

  expect(notifier.showError).toHaveBeenCalledWith('delete failed');
});

// --- behavior pins (issue #1662) ---

function deferred<T>() {
  let resolve!: (v: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

test('starts empty and loading, requesting pages of 100 circles with members', async () => {
  const d = deferred<ReturnType<typeof emptyListResponse>>();
  vi.mocked(listCircles).mockReturnValue(d.promise);
  const { result } = renderHook(() => useCircles());
  expect(result.current.circles).toEqual([]);
  expect(result.current.members).toEqual([]);
  expect(result.current.circleNamesByUid.size).toBe(0);
  expect(result.current.loading).toBe(true);
  expect(listCircles).toHaveBeenCalledWith({ limit: 100, include_members: true });
  await act(async () => {
    d.resolve(emptyListResponse());
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
});

test('tolerates a response without circles or members', async () => {
  vi.mocked(listCircles).mockResolvedValue({} as never);
  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.circles).toEqual([]);
  expect(result.current.members).toEqual([]);
});

test('a failed load logs its operation, and a refresh clears the error', async () => {
  vi.mocked(listCircles).mockRejectedValueOnce(new UserFacingError('offline'));
  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.error).toBe('offline'));
  expect(console.error).toHaveBeenCalledWith('[fetching circles] Error:', expect.anything());

  const d = deferred<ReturnType<typeof emptyListResponse>>();
  vi.mocked(listCircles).mockReturnValueOnce(d.promise);
  act(() => {
    void result.current.refresh();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  expect(result.current.error).toBeNull();
  await act(async () => {
    d.resolve(emptyListResponse());
  });
});

test('circleNamesByUid collects several circles per contact and tracks reloads', async () => {
  vi.mocked(listCircles).mockResolvedValueOnce({
    circles: [circle('c-1', 'Family'), circle('c-2', 'Work')],
    members: [member('c-1', 'uid-1'), member('c-2', 'uid-1')],
    total: 2,
    next_cursor: '',
    limit: 200,
  });
  const { result } = renderHook(() => useCircles());
  await waitFor(() =>
    expect(result.current.circleNamesByUid.get('uid-1')).toEqual(['Family', 'Work']),
  );
  vi.mocked(listCircles).mockResolvedValueOnce({
    circles: [circle('c-1', 'Family')],
    members: [member('c-1', 'uid-1')],
    total: 1,
    next_cursor: '',
    limit: 200,
  });
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.circleNamesByUid.get('uid-1')).toEqual(['Family']);
});

test('create, rename and delete failures log their operation and use the latest notifier', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse() as never);
  vi.mocked(createCircle).mockRejectedValue(new UserFacingError('c'));
  vi.mocked(updateCircle).mockRejectedValue(new UserFacingError('u'));
  vi.mocked(deleteCircle).mockRejectedValue(new UserFacingError('d'));
  const first = { showError: vi.fn() };
  const second = { showError: vi.fn() };
  const { result, rerender } = renderHook(({ n }) => useCircles(n), {
    initialProps: { n: first },
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  rerender({ n: second });
  await act(async () => {
    await expect(result.current.handleCreate('x')).rejects.toThrow('c');
    await expect(result.current.handleUpdate('c-1', 'x')).rejects.toThrow('u');
    await expect(result.current.handleDelete('c-1')).rejects.toThrow('d');
  });
  expect(first.showError).not.toHaveBeenCalled();
  expect(second.showError.mock.calls.map((c) => c[0])).toEqual(['c', 'u', 'd']);
  for (const op of ['creating circle', 'updating circle', 'deleting circle']) {
    expect(console.error).toHaveBeenCalledWith(`[${op}] Error:`, expect.anything());
  }
  expect(listCircles).toHaveBeenCalledTimes(1);
});

test('handleCreate and handleUpdate pass metadata through to the API', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  vi.mocked(createCircle).mockResolvedValue({ message: 'created', circle: circle('c-new', 'New') });
  vi.mocked(updateCircle).mockResolvedValue(circle('c-1', 'X'));

  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.handleCreate('New', { color: 'blue' });
    await result.current.handleUpdate('c-1', 'X', { description: 'd', color: '' });
  });

  expect(createCircle).toHaveBeenCalledWith('New', { color: 'blue' });
  expect(updateCircle).toHaveBeenCalledWith('c-1', 'X', { description: 'd', color: '' });
});

// Issue #2362: the list is shown in name order, and a created circle lands in
// its sorted position immediately (before any reload).
test('circles are ordered by name, case-insensitively', async () => {
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('3', 'c'), circle('1', 'A'), circle('2', 'b')],
    total: 3,
    next_cursor: '',
    limit: 200,
  });
  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(result.current.circles.map((c) => c.name)).toEqual(['A', 'b', 'c']);
});

test('a created circle is inserted in sorted position without a reload', async () => {
  vi.mocked(listCircles).mockResolvedValue({
    circles: [circle('1', 'a'), circle('3', 'c')],
    total: 2,
    next_cursor: '',
    limit: 200,
  });
  vi.mocked(createCircle).mockResolvedValue({ message: 'ok', circle: circle('2', 'b') });
  const { result } = renderHook(() => useCircles());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.handleCreate('b');
  });

  expect(listCircles).toHaveBeenCalledTimes(1);
  expect(result.current.circles.map((c) => c.name)).toEqual(['a', 'b', 'c']);
});

test('a duplicate-name failure is rethrown without a snackbar (the dialog shows it inline)', async () => {
  vi.mocked(listCircles).mockResolvedValue(emptyListResponse());
  const dup = new ApiError('dup', 'CONFLICT', 409, undefined, undefined, 'circle_already_exists');
  vi.mocked(createCircle).mockRejectedValue(dup);
  vi.mocked(updateCircle).mockRejectedValue(dup);
  const notifier = { showError: vi.fn() };
  const { result } = renderHook(() => useCircles(notifier));
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await expect(result.current.handleCreate('Work')).rejects.toBe(dup);
    await expect(result.current.handleUpdate('1', 'Work')).rejects.toBe(dup);
  });
  expect(notifier.showError).not.toHaveBeenCalled();
});
