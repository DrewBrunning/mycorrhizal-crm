import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { getTwoFactorStatus } from '../api/users';
import { listPasskeys } from '../api/webauthn';
import { useSecondFactorStatus } from './useSecondFactorStatus';

afterEach(cleanup);

vi.mock('../api/users', () => ({ getTwoFactorStatus: vi.fn() }));
vi.mock('../api/webauthn', () => ({ listPasskeys: vi.fn() }));

beforeEach(() => {
  vi.mocked(getTwoFactorStatus).mockReset();
  vi.mocked(listPasskeys).mockReset();
});

const passkey = {
  id: 'p1',
  name: 'Laptop',
  created_at: '2026-01-01T00:00:00Z',
};

test('starts loading and reports both second factors once the reads succeed', async () => {
  vi.mocked(getTwoFactorStatus).mockResolvedValue({ enabled: true });
  vi.mocked(listPasskeys).mockResolvedValue([passkey]);

  const { result } = renderHook(() => useSecondFactorStatus());
  expect(result.current.state).toBe('loading');

  await waitFor(() => expect(result.current.state).toBe('ready'));
  expect(result.current.totpEnabled).toBe(true);
  expect(result.current.hasPasskey).toBe(true);
  expect(getTwoFactorStatus).toHaveBeenCalledTimes(1);
  expect(listPasskeys).toHaveBeenCalledTimes(1);
});

test('a failed load reports an error and no assumed factors', async () => {
  vi.mocked(getTwoFactorStatus).mockRejectedValue(new Error('offline'));
  vi.mocked(listPasskeys).mockResolvedValue([]);

  const { result } = renderHook(() => useSecondFactorStatus());
  await waitFor(() => expect(result.current.state).toBe('error'));
  expect(result.current.totpEnabled).toBe(false);
  expect(result.current.hasPasskey).toBe(false);
});

test('reloads on mycorrhizal:second-factor-changed', async () => {
  vi.mocked(getTwoFactorStatus)
    .mockResolvedValueOnce({ enabled: false })
    .mockResolvedValueOnce({ enabled: true });
  vi.mocked(listPasskeys).mockResolvedValueOnce([]).mockResolvedValueOnce([passkey]);

  const { result } = renderHook(() => useSecondFactorStatus());
  await waitFor(() => expect(result.current.state).toBe('ready'));
  expect(result.current.totpEnabled).toBe(false);
  expect(result.current.hasPasskey).toBe(false);

  act(() => {
    window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
  });

  await waitFor(() => expect(result.current.totpEnabled).toBe(true));
  expect(result.current.state).toBe('ready');
  expect(result.current.hasPasskey).toBe(true);
  expect(getTwoFactorStatus).toHaveBeenCalledTimes(2);
  expect(listPasskeys).toHaveBeenCalledTimes(2);
});

test('a failed reload reports error instead of keeping the old values as current', async () => {
  vi.mocked(getTwoFactorStatus).mockResolvedValueOnce({ enabled: true });
  vi.mocked(listPasskeys).mockResolvedValueOnce([passkey]);

  const { result } = renderHook(() => useSecondFactorStatus());
  await waitFor(() => expect(result.current.state).toBe('ready'));

  vi.mocked(getTwoFactorStatus).mockRejectedValueOnce(new Error('offline'));
  vi.mocked(listPasskeys).mockResolvedValueOnce([passkey]);
  await act(async () => {
    await result.current.refresh();
  });

  expect(result.current.state).toBe('error');
  expect(result.current.totpEnabled).toBe(false);
  expect(result.current.hasPasskey).toBe(false);

  vi.mocked(getTwoFactorStatus).mockResolvedValueOnce({ enabled: false });
  vi.mocked(listPasskeys).mockResolvedValueOnce([]);
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.state).toBe('ready');
  expect(result.current.totpEnabled).toBe(false);
  expect(result.current.hasPasskey).toBe(false);
});

test('a stale failed reload does not overwrite a newer ready state', async () => {
  let rejectFirst: (reason: Error) => void = () => {};
  const first = new Promise<{ enabled: boolean }>((_resolve, reject) => {
    rejectFirst = reject;
  });
  vi.mocked(getTwoFactorStatus).mockReturnValueOnce(first).mockResolvedValueOnce({ enabled: true });
  vi.mocked(listPasskeys).mockResolvedValueOnce([]).mockResolvedValueOnce([passkey]);

  const { result } = renderHook(() => useSecondFactorStatus());
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.state).toBe('ready');
  expect(result.current.totpEnabled).toBe(true);

  await act(async () => {
    rejectFirst(new Error('stale failure'));
    await Promise.resolve();
  });
  expect(result.current.state).toBe('ready');
  expect(result.current.totpEnabled).toBe(true);
  expect(result.current.hasPasskey).toBe(true);
});
