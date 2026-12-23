import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { type Contact, getContactsByUid } from '../api/contacts';
import { type Feed, listFeeds, revokeAllFeeds, revokeFeed, rotateFeed } from '../api/feeds';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { feedContactName, useFeeds } from './useFeeds';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

vi.mock('../api/feeds', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/feeds')>();
  return {
    ...actual,
    listFeeds: vi.fn(),
    rotateFeed: vi.fn(),
    revokeFeed: vi.fn(),
    revokeAllFeeds: vi.fn(),
  };
});
vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, getContactsByUid: vi.fn() };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(listFeeds).mockReset();
  vi.mocked(rotateFeed).mockReset();
  vi.mocked(revokeFeed).mockReset();
  vi.mocked(revokeAllFeeds).mockReset();
  vi.mocked(getContactsByUid).mockReset();
  vi.mocked(getContactsByUid).mockResolvedValue(new Map());
});

function feed(overrides: Partial<Feed> = {}): Feed {
  return {
    id: 'f1',
    name: 'Feed',
    kind: 'aggregate',
    entity_id: '',
    detail: 'headlines',
    created_at: '2026-01-01T00:00:00Z',
    last_accessed_at: null,
    ...overrides,
  };
}

const alice = { ID: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Smith' } as Contact;

test('feedContactName joins first and last, falls back to nickname, else empty', () => {
  expect(feedContactName(alice)).toBe('Alice Smith');
  expect(feedContactName({ ...alice, firstname: '', lastname: '', nickname: 'Al' })).toBe('Al');
  expect(feedContactName({ ...alice, firstname: '', lastname: '' })).toBe('');
});

test('refresh loads feeds and resolves contact-feed names in one lookup', async () => {
  vi.mocked(listFeeds).mockResolvedValue([
    feed({ id: 'a' }),
    feed({ id: 'b', kind: 'contact', entity_id: 'alice-uid' }),
  ]);
  vi.mocked(getContactsByUid).mockResolvedValue(new Map([['alice-uid', alice]]));
  const { result } = renderHook(() => useFeeds());

  await act(async () => {
    await result.current.refresh();
  });

  expect(result.current.feeds).toHaveLength(2);
  expect(result.current.contactNames.get('alice-uid')).toBe('Alice Smith');
  expect(getContactsByUid).toHaveBeenCalledWith(['alice-uid']);
  expect(result.current.loading).toBe(false);
  expect(result.current.error).toBeNull();
});

test('refresh skips the contact lookup when there are no contact feeds', async () => {
  vi.mocked(listFeeds).mockResolvedValue([feed()]);
  const { result } = renderHook(() => useFeeds());
  await act(async () => {
    await result.current.refresh();
  });
  expect(getContactsByUid).not.toHaveBeenCalled();
});

test('a failed refresh records an error and stops loading', async () => {
  vi.mocked(listFeeds).mockRejectedValue(new UserFacingError('down'));
  const { result } = renderHook(() => useFeeds());
  await act(async () => {
    await result.current.refresh();
  });
  await waitFor(() => expect(result.current.error).not.toBeNull());
  expect(result.current.loading).toBe(false);
});

test('handleRotate returns the new URL and refreshes the list', async () => {
  vi.mocked(listFeeds).mockResolvedValue([]);
  vi.mocked(rotateFeed).mockResolvedValue({ feed: feed(), url: '/x?token=new' });
  const { result } = renderHook(() => useFeeds());

  let out: { url: string } | undefined;
  await act(async () => {
    out = await result.current.handleRotate('f1');
  });

  expect(rotateFeed).toHaveBeenCalledWith('f1');
  expect(out?.url).toBe('/x?token=new');
  expect(listFeeds).toHaveBeenCalledTimes(1);
});

test('handleRotate notifies and rethrows on failure', async () => {
  const showError = vi.fn();
  vi.mocked(rotateFeed).mockRejectedValue(new UserFacingError('nope'));
  const { result } = renderHook(() => useFeeds({ showError }));

  await act(async () => {
    await expect(result.current.handleRotate('f1')).rejects.toThrow('nope');
  });
  expect(showError).toHaveBeenCalled();
  expect(listFeeds).not.toHaveBeenCalled();
});

test('handleRevoke revokes then refreshes; failure notifies and rethrows', async () => {
  const showError = vi.fn();
  vi.mocked(listFeeds).mockResolvedValue([]);
  vi.mocked(revokeFeed).mockResolvedValueOnce(undefined);
  const { result } = renderHook(() => useFeeds({ showError }));

  await act(async () => {
    await result.current.handleRevoke('f1');
  });
  expect(revokeFeed).toHaveBeenCalledWith('f1');
  expect(listFeeds).toHaveBeenCalledTimes(1);

  vi.mocked(revokeFeed).mockRejectedValueOnce(new UserFacingError('nope'));
  await act(async () => {
    await expect(result.current.handleRevoke('f2')).rejects.toThrow('nope');
  });
  expect(showError).toHaveBeenCalledTimes(1);
});

test('handleRevokeAll returns the count and refreshes; failure notifies and rethrows', async () => {
  const showError = vi.fn();
  vi.mocked(listFeeds).mockResolvedValue([]);
  vi.mocked(revokeAllFeeds).mockResolvedValueOnce({ revoked: 4 });
  const { result } = renderHook(() => useFeeds({ showError }));

  let count = 0;
  await act(async () => {
    count = await result.current.handleRevokeAll();
  });
  expect(count).toBe(4);
  expect(listFeeds).toHaveBeenCalledTimes(1);

  vi.mocked(revokeAllFeeds).mockRejectedValueOnce(new UserFacingError('nope'));
  await act(async () => {
    await expect(result.current.handleRevokeAll()).rejects.toThrow('nope');
  });
  expect(showError).toHaveBeenCalledTimes(1);
});

// --- behavior pins (issue #1662) ---

function deferred<T>() {
  let resolve!: (v: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

test('starts empty, reports loading while the list loads, and a failure is logged then cleared on retry', async () => {
  const d = deferred<Feed[]>();
  vi.mocked(listFeeds).mockReturnValueOnce(d.promise);
  const { result } = renderHook(() => useFeeds());
  expect(result.current.feeds).toEqual([]);
  expect(result.current.contactNames.size).toBe(0);
  // No mount effect: the page calls refresh, so the hook starts in the loading state.
  expect(result.current.loading).toBe(true);
  act(() => {
    void result.current.refresh();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  await act(async () => {
    d.resolve([]);
  });
  await waitFor(() => expect(result.current.loading).toBe(false));

  vi.mocked(listFeeds).mockRejectedValueOnce(new UserFacingError('offline'));
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.error).toBe('offline');
  expect(console.error).toHaveBeenCalledWith('[fetching feeds] Error:', expect.anything());

  const d2 = deferred<Feed[]>();
  vi.mocked(listFeeds).mockReturnValueOnce(d2.promise);
  act(() => {
    void result.current.refresh();
  });
  await waitFor(() => expect(result.current.loading).toBe(true));
  expect(result.current.error).toBeNull();
  await act(async () => {
    d2.resolve([]);
  });
});

test('a feed list with only contact feeds looks up exactly their uids', async () => {
  vi.mocked(listFeeds).mockResolvedValue([
    feed({ id: 'a', kind: 'contact', entity_id: 'alice-uid' }),
    feed({ id: 'b', kind: 'aggregate' }),
  ]);
  vi.mocked(getContactsByUid).mockResolvedValue(new Map([['alice-uid', alice]]));
  const { result } = renderHook(() => useFeeds());
  await act(async () => {
    await result.current.refresh();
  });
  expect(getContactsByUid).toHaveBeenCalledWith(['alice-uid']);
  expect(result.current.contactNames.get('alice-uid')).toBe('Alice Smith');
});

test('rotate, revoke and revoke-all log their own operation', async () => {
  vi.mocked(listFeeds).mockResolvedValue([]);
  vi.mocked(rotateFeed).mockRejectedValue(new UserFacingError('r'));
  vi.mocked(revokeFeed).mockRejectedValue(new UserFacingError('v'));
  vi.mocked(revokeAllFeeds).mockRejectedValue(new UserFacingError('a'));
  const { result } = renderHook(() => useFeeds());
  await act(async () => {
    await expect(result.current.handleRotate('x')).rejects.toThrow('r');
    await expect(result.current.handleRevoke('x')).rejects.toThrow('v');
    await expect(result.current.handleRevokeAll()).rejects.toThrow('a');
  });
  for (const op of ['rotating feed', 'revoking feed', 'revoking all feeds']) {
    expect(console.error).toHaveBeenCalledWith(`[${op}] Error:`, expect.anything());
  }
});
