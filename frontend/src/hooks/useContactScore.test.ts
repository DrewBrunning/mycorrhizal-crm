import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { type ContactScoreResponse, getContactScore } from '../api/contactScore';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { useContactScore } from './useContactScore';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

vi.mock('../api/contactScore', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contactScore')>();
  return {
    ...actual,
    getContactScore: vi.fn(),
  };
});

beforeEach(() => {
  silenceAppConsoleErrors();
  vi.mocked(getContactScore).mockReset();
});

const score: ContactScoreResponse = {
  contact_id: 1,
  score: 72,
  band: 'moss',
  recency: {
    value: 80,
    weight: 35,
    reason: 'Last qualifying interaction 5 day(s) ago',
    reason_code: 'recency_days',
    reason_params: { days: 5, interval_days: 14 },
  },
  frequency: {
    value: 60,
    weight: 20,
    reason: 'Roughly on pace',
    reason_code: 'frequency_count',
    reason_params: { count: 3, window_days: 180, expected: 12.9 },
  },
  closeness: {
    value: 85,
    weight: 20,
    reason: 'Marked as close',
    reason_code: 'closeness_unknown',
    reason_params: {},
  },
  reach_out: {
    value: 100,
    weight: 15,
    reason: 'No reach-out overdue',
    reason_code: 'reach_out_none',
    reason_params: {},
  },
  last_updated: {
    value: 90,
    weight: 10,
    reason: 'Profile recently updated',
    reason_code: 'last_updated_days',
    reason_params: { days: 12 },
  },
  target: null,
};

test('loads the score on mount', async () => {
  vi.mocked(getContactScore).mockResolvedValue(score);

  const { result } = renderHook(() => useContactScore(1));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getContactScore).toHaveBeenCalledWith(1);
  expect(result.current.score).toEqual(score);
  expect(result.current.error).toBeNull();
});

test('does not fetch when no contact id is given', async () => {
  const { result } = renderHook(() => useContactScore(undefined));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(getContactScore).not.toHaveBeenCalled();
  expect(result.current.score).toBeNull();
});

test('refetches when the contact id changes', async () => {
  vi.mocked(getContactScore).mockResolvedValue(score);

  const { result, rerender } = renderHook(({ id }) => useContactScore(id), {
    initialProps: { id: 1 },
  });
  await waitFor(() => expect(result.current.loading).toBe(false));
  expect(getContactScore).toHaveBeenLastCalledWith(1);

  rerender({ id: 2 });
  await waitFor(() => expect(getContactScore).toHaveBeenLastCalledWith(2));
});

test('sets error when the fetch fails', async () => {
  vi.mocked(getContactScore).mockRejectedValue(new UserFacingError('boom'));

  const { result } = renderHook(() => useContactScore(1));
  await waitFor(() => expect(result.current.loading).toBe(false));

  expect(result.current.error).toBe('boom');
  expect(result.current.score).toBeNull();
});

test('refreshScore re-fetches on demand', async () => {
  vi.mocked(getContactScore).mockResolvedValue(score);

  const { result } = renderHook(() => useContactScore(1));
  await waitFor(() => expect(result.current.loading).toBe(false));

  vi.mocked(getContactScore).mockClear();
  await result.current.refreshScore();

  expect(getContactScore).toHaveBeenCalledWith(1);
});

// --- behavior pins (issue #1662) ---

test('a failed load is logged by operation and the next refresh clears the error', async () => {
  vi.mocked(getContactScore).mockRejectedValueOnce(new UserFacingError('down'));
  const { result } = renderHook(() => useContactScore(1));
  await waitFor(() => expect(result.current.error).toBe('down'));
  expect(console.error).toHaveBeenCalledWith(
    '[fetching relationship health score] Error:',
    expect.anything(),
  );

  vi.mocked(getContactScore).mockResolvedValueOnce(score);
  await act(async () => {
    await result.current.refreshScore();
  });
  expect(result.current.error).toBeNull();
  expect(result.current.score).toEqual(score);
});

test('refetches when refreshKey changes (issue #1735: crm.ambient toggled)', async () => {
  vi.mocked(getContactScore).mockResolvedValue(score);

  const { rerender } = renderHook(({ key }) => useContactScore(1, key), {
    initialProps: { key: false },
  });
  await waitFor(() => expect(getContactScore).toHaveBeenCalledTimes(1));

  rerender({ key: true });
  await waitFor(() => expect(getContactScore).toHaveBeenCalledTimes(2));
});

test('a stale score for the previous contact cannot overwrite the current one', async () => {
  let releaseOld!: (v: ContactScoreResponse) => void;
  let releaseNew!: (v: ContactScoreResponse) => void;
  const oldRequest = new Promise<ContactScoreResponse>((resolve) => {
    releaseOld = resolve;
  });
  const newRequest = new Promise<ContactScoreResponse>((resolve) => {
    releaseNew = resolve;
  });
  vi.mocked(getContactScore).mockReturnValueOnce(oldRequest).mockReturnValueOnce(newRequest);

  const { result, rerender } = renderHook(({ id }) => useContactScore(id), {
    initialProps: { id: 1 },
  });
  await waitFor(() => expect(getContactScore).toHaveBeenCalledWith(1));

  rerender({ id: 2 });
  await waitFor(() => expect(getContactScore).toHaveBeenCalledWith(2));

  await act(async () => {
    releaseNew({ ...score, contact_id: 2, score: 2 });
    await newRequest;
  });
  await act(async () => {
    releaseOld({ ...score, contact_id: 1, score: 1 });
    await oldRequest;
  });

  expect(result.current.score?.contact_id).toBe(2);
  expect(result.current.score?.score).toBe(2);
});

test('changing contact clears the previous score before the new request settles', async () => {
  let release!: (v: ContactScoreResponse) => void;
  const pending = new Promise<ContactScoreResponse>((resolve) => {
    release = resolve;
  });
  vi.mocked(getContactScore).mockResolvedValue(score);
  const { result, rerender } = renderHook(({ id }) => useContactScore(id), {
    initialProps: { id: 1 },
  });
  await waitFor(() => expect(result.current.score?.contact_id).toBe(1));

  vi.mocked(getContactScore).mockReturnValueOnce(pending);
  rerender({ id: 2 });
  expect(result.current.score).toBeNull();

  await act(async () => {
    release({ ...score, contact_id: 2 });
    await pending;
  });
  expect(result.current.score?.contact_id).toBe(2);
});

test('a stale failure for the previous contact cannot put an error on the current one', async () => {
  let failOld!: (e: Error) => void;
  const oldRequest = new Promise<ContactScoreResponse>((_, reject) => {
    failOld = reject;
  });
  vi.mocked(getContactScore)
    .mockReturnValueOnce(oldRequest)
    .mockResolvedValueOnce({ ...score, contact_id: 2 });

  const { result, rerender } = renderHook(({ id }) => useContactScore(id), {
    initialProps: { id: 1 },
  });
  await waitFor(() => expect(getContactScore).toHaveBeenCalledWith(1));

  rerender({ id: 2 });
  await waitFor(() => expect(result.current.score?.contact_id).toBe(2));

  await act(async () => {
    failOld(new Error('contact 1 failed'));
    await oldRequest.catch(() => undefined);
  });

  expect(result.current.error).toBeNull();
  expect(result.current.score?.contact_id).toBe(2);
  expect(result.current.loading).toBe(false);
});
