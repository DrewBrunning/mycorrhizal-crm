import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { getHealth, type HealthResponse } from '../api/health';
import { resetServerCapabilities, useServerCapabilities } from './useServerCapabilities';

vi.mock('../api/health', () => ({ getHealth: vi.fn() }));

const getHealthMock = vi.mocked(getHealth);

function health(capabilities?: string[]): HealthResponse {
  return {
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities,
  };
}

beforeEach(() => {
  resetServerCapabilities();
  getHealthMock.mockReset();
});

afterEach(cleanup);

test('several users of the hook share one request', async () => {
  getHealthMock.mockResolvedValue(health(['carddav']));
  const { result } = renderHook(() => [useServerCapabilities(), useServerCapabilities()]);

  expect(result.current[0].status).toBe('loading');
  expect(result.current[0].has('carddav')).toBe(false);
  await waitFor(() => expect(result.current[1].status).toBe('ready'));
  expect(result.current[0].status).toBe('ready');
  expect(result.current[0].has('carddav')).toBe(true);
  expect(result.current[0].has('caldav')).toBe(false);
  expect(getHealthMock).toHaveBeenCalledTimes(1);
});

test('a successful answer is kept for later users', async () => {
  getHealthMock.mockResolvedValue(health(['carddav']));
  const first = renderHook(() => useServerCapabilities());
  await waitFor(() => expect(first.result.current.status).toBe('ready'));
  first.unmount();

  const second = renderHook(() => useServerCapabilities());
  // No loading frame once the answer is known.
  expect(second.result.current.status).toBe('ready');
  expect(second.result.current.has('carddav')).toBe(true);
  expect(getHealthMock).toHaveBeenCalledTimes(1);
});

test('a failure is not kept', async () => {
  const failure = new Error('boom');
  getHealthMock.mockRejectedValueOnce(failure).mockResolvedValue(health(['carddav']));
  const first = renderHook(() => useServerCapabilities());
  await waitFor(() => expect(first.result.current.status).toBe('error'));
  expect(first.result.current.error).toBe(failure);
  expect(first.result.current.has('carddav')).toBe(false);
  first.unmount();

  const second = renderHook(() => useServerCapabilities());
  await waitFor(() => expect(second.result.current.status).toBe('ready'));
  expect(getHealthMock).toHaveBeenCalledTimes(2);
});

test('retry asks again after a failure', async () => {
  getHealthMock.mockRejectedValueOnce(new Error('boom')).mockResolvedValue(health(['caldav']));
  const { result } = renderHook(() => useServerCapabilities());
  await waitFor(() => expect(result.current.status).toBe('error'));

  act(() => result.current.retry());
  expect(result.current.status).toBe('loading');
  await waitFor(() => expect(result.current.status).toBe('ready'));
  expect(result.current.has('caldav')).toBe(true);
  expect(getHealthMock).toHaveBeenCalledTimes(2);
});

test('an answer without capabilities is a failure that says so', async () => {
  getHealthMock.mockResolvedValue(health(undefined));
  const { result } = renderHook(() => useServerCapabilities());

  await waitFor(() => expect(result.current.status).toBe('error'));
  expect(result.current.capabilitiesMissing).toBe(true);
  expect(result.current.has('carddav')).toBe(false);
});
