import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { getGraph } from '../api/graph';
import i18n from '../i18n/config';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import type { GraphResponse } from '../types/graph';
import { UserFacingError } from '../utils/userFacingError';
import { useGraph } from './useGraph';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.restoreAllMocks();
});

vi.mock('../api/graph', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/graph')>();
  return { ...actual, getGraph: vi.fn() };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(getGraph).mockReset();
});

const graphResponse: GraphResponse = {
  nodes: [
    { id: 'c-1', type: 'contact', label: 'Alice' },
    { id: 'c-2', type: 'contact', label: 'Bob' },
  ],
  edges: [{ id: 'e-1', source: 'c-1', target: 'c-2', type: 'relationship', label: 'friend_of' }],
};

test('loads graph data on mount', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue(graphResponse);

  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getGraph).toHaveBeenCalledTimes(1);
  expect(result.current.data).toEqual(graphResponse);
  expect(result.current.error).toBeNull();
});

test('refetch re-runs the request', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue(graphResponse);

  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));

  await act(async () => {
    await result.current.refetch();
  });

  expect(getGraph).toHaveBeenCalledTimes(2);
});

test('sets an auth error when not authenticated', async () => {
  localStorage.clear();

  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));

  // The guard's own text is developer English; the UI shows translated text (#2920).
  expect(result.current.error).toBe(i18n.t('common.unexpectedError'));
  expect(result.current.data).toBeNull();
  expect(getGraph).not.toHaveBeenCalled();
});

test('sets error when the fetch fails', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockRejectedValue(new UserFacingError('boom'));

  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.error).toBe('boom');
  expect(result.current.data).toBeNull();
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

test('ignores a stale success that settles after a newer fetch', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  const first = deferred<GraphResponse>();
  const second = deferred<GraphResponse>();
  vi.mocked(getGraph).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);

  const { result } = renderHook(() => useGraph());
  await act(async () => {});

  // Fire a refetch while the initial request is still in flight.
  const refetchPromise = result.current.refetch();
  await act(async () => {
    second.resolve(graphResponse);
    await refetchPromise;
  });
  expect(result.current.data).toEqual(graphResponse);

  // The stale first request settling afterwards must not clobber it.
  await act(async () => {
    first.resolve({ nodes: [], edges: [] });
  });
  expect(result.current.data).toEqual(graphResponse);
});

test('ignores a stale failure that settles after a newer fetch', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  const first = deferred<GraphResponse>();
  const second = deferred<GraphResponse>();
  vi.mocked(getGraph).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);

  const { result } = renderHook(() => useGraph());
  await act(async () => {});

  const refetchPromise = result.current.refetch();
  await act(async () => {
    second.resolve(graphResponse);
    await refetchPromise;
  });
  expect(result.current.error).toBeNull();

  await act(async () => {
    first.reject(new Error('stale failure'));
  });
  expect(result.current.error).toBeNull();
  expect(result.current.data).toEqual(graphResponse);
});

test('defaults to empty arrays when the response omits nodes or edges', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue({} as GraphResponse);

  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.data).toEqual({ nodes: [], edges: [] });
});

// --- behavior pins (issue #1662) ---

test('starts empty; loading is true while the graph loads and an old error is cleared by refetch', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockRejectedValueOnce(new UserFacingError('boom'));
  const { result } = renderHook(() => useGraph());
  expect(result.current.data).toBeNull();
  await waitFor(() => expect(result.current.error).toBe('boom'));
  expect(console.error).toHaveBeenCalledWith('[fetching network graph] Error:', expect.anything());

  const d = deferred<GraphResponse>();
  vi.mocked(getGraph).mockReturnValueOnce(d.promise);
  act(() => {
    void result.current.refetch();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  expect(result.current.error).toBeNull();
  await act(async () => {
    d.resolve(graphResponse);
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
});

test('a stale response that lands last neither overwrites nor ends loading', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  const first = deferred<GraphResponse>();
  const second = deferred<GraphResponse>();
  vi.mocked(getGraph).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);
  const { result } = renderHook(() => useGraph());
  act(() => {
    void result.current.refetch();
  });
  await waitFor(() => expect(getGraph).toHaveBeenCalledTimes(2));
  await act(async () => {
    first.resolve(graphResponse);
  });
  expect(result.current.data).toBeNull();
  expect(result.current.loading).toBe(true);
});

// Issue #1791: the default request is the ego-network (`?full=false` on the
// wire); `full` opts into the whole account and refetches when it changes.
test('useGraph(true) requests the full graph', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue(graphResponse);

  const { result } = renderHook(() => useGraph(true));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getGraph).toHaveBeenCalledWith({ full: true });
});

test('the default request asks for the ego view, and flipping full refetches', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue({ ...graphResponse, scoped: true, depth: 2 });

  const { result, rerender } = renderHook(({ full }) => useGraph(full), {
    initialProps: { full: false },
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(getGraph).toHaveBeenLastCalledWith();
  expect(result.current.data?.scoped).toBe(true);
  expect(result.current.data?.depth).toBe(2);

  rerender({ full: true });
  await waitFor(() => expect(getGraph).toHaveBeenCalledTimes(2));
  expect(getGraph).toHaveBeenLastCalledWith({ full: true });
});

// ADR 0043 decision 2 / issue #2301: entity nodes and edges are opt-in and are
// merged into the graph as `entity`-typed nodes/edges, never mixed into the
// contact or relationship data.
test('without includeEntities the request does not ask for them and no entity node appears', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue(graphResponse);
  const { result } = renderHook(() => useGraph());
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(getGraph).toHaveBeenCalledWith();
  expect(result.current.data?.nodes.some((n) => n.type === 'entity')).toBe(false);
});

test('includeEntities requests them and merges entity_nodes/entity_edges as entity-typed items', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue({
    ...graphResponse,
    entity_nodes: [{ id: 'e-ent1', kind: 'organisation', label: 'Acme' }],
    entity_edges: [{ id: 'ee-l1', source: 'c-1', target: 'e-ent1' }],
  });
  const { result } = renderHook(() => useGraph(true, true));
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(getGraph).toHaveBeenCalledWith({ full: true, includeEntities: true });
  expect(result.current.data?.nodes).toContainEqual({
    id: 'e-ent1',
    type: 'entity',
    label: 'Acme',
    entity_kind: 'organisation',
  });
  expect(result.current.data?.edges).toContainEqual({
    id: 'ee-l1',
    source: 'c-1',
    target: 'e-ent1',
    type: 'entity',
    label: '',
  });
});

test('toggling includeEntities refetches', async () => {
  localStorage.setItem('user_info', JSON.stringify({ user_id: 1 }));
  vi.mocked(getGraph).mockResolvedValue(graphResponse);
  const { result, rerender } = renderHook(({ inc }) => useGraph(false, inc), {
    initialProps: { inc: false },
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  rerender({ inc: true });
  await waitFor(() => expect(getGraph).toHaveBeenCalledTimes(2));
  expect(getGraph).toHaveBeenLastCalledWith({ includeEntities: true });
});
