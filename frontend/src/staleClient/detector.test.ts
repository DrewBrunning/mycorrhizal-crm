import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import type { HealthResponse } from '../api/health';
import { getHealth } from '../api/health';
import {
  type BlockNotice,
  CHECK_INTERVAL_MS,
  checkNow,
  dismissBlockedNotice,
  onStaleClientNotice,
  reloadBlockedClient,
  resetStaleClientDetectorForTest,
  startStaleClientDetector,
  stopStaleClientDetector,
} from './detector';
import { nextDirtyKey, reportDirty, resetDirtyTrackerForTest } from './dirty';
import { forceReloadToCurrentBuild, hasRecentlyForcedReload } from './reload';
import { resetClientBuildIdentityForTest, setClientBuildIdentityForTest } from './version';

vi.mock('../api/health', () => ({ getHealth: vi.fn() }));
vi.mock('./reload', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./reload')>();
  return {
    ...actual,
    forceReloadToCurrentBuild: vi.fn(async () => {}),
    hasRecentlyForcedReload: vi.fn(() => false),
  };
});

const mockedGetHealth = vi.mocked(getHealth);
const mockedForceReload = vi.mocked(forceReloadToCurrentBuild);
const mockedRecentlyReloaded = vi.mocked(hasRecentlyForcedReload);

function healthBody(overrides: Partial<HealthResponse> = {}): HealthResponse {
  return {
    status: 'healthy',
    timestamp: '2026-09-06T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '0.6.10',
    api_contract_version: 'v1',
    ...overrides,
  };
}

function subscribe() {
  const notices: BlockNotice[] = [];
  const unsubscribe = onStaleClientNotice((notice) => notices.push(notice));
  return { notices, unsubscribe };
}

beforeEach(() => {
  setClientBuildIdentityForTest('0.6.8');
  mockedRecentlyReloaded.mockReturnValue(false);
  mockedForceReload.mockResolvedValue(undefined);
});

afterEach(() => {
  resetStaleClientDetectorForTest();
  resetDirtyTrackerForTest();
  resetClientBuildIdentityForTest();
  vi.clearAllMocks();
});

describe('startStaleClientDetector', () => {
  test('is a no-op on an unversioned (dev/test) build', () => {
    resetClientBuildIdentityForTest();
    expect(startStaleClientDetector()).toBe(false);
    expect(mockedGetHealth).not.toHaveBeenCalled();
  });

  test('checkNow is a no-op on an unversioned (dev/test) build', async () => {
    resetClientBuildIdentityForTest();
    await checkNow();
    expect(mockedGetHealth).not.toHaveBeenCalled();
  });

  test('starts and runs an immediate contract check on a stamped build', async () => {
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    expect(startStaleClientDetector()).toBe(true);
    await vi.waitFor(() => expect(mockedGetHealth).toHaveBeenCalled());
    stopStaleClientDetector();
  });

  test('a second start is a no-op and does not add a second interval', () => {
    const setIntervalSpy = vi.spyOn(window, 'setInterval');
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    expect(startStaleClientDetector()).toBe(true);
    expect(startStaleClientDetector()).toBe(true);
    expect(setIntervalSpy).toHaveBeenCalledTimes(1);
    stopStaleClientDetector();
    setIntervalSpy.mockRestore();
  });

  test('re-checks on the configured interval', async () => {
    vi.useFakeTimers();
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    startStaleClientDetector();
    await vi.advanceTimersByTimeAsync(CHECK_INTERVAL_MS);
    expect(mockedGetHealth).toHaveBeenCalledTimes(2);
    stopStaleClientDetector();
    vi.useRealTimers();
  });

  test('checks when the tab regains focus or becomes visible', async () => {
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    startStaleClientDetector();
    await vi.waitFor(() => expect(mockedGetHealth).toHaveBeenCalledTimes(1));

    window.dispatchEvent(new Event('focus'));
    await vi.waitFor(() => expect(mockedGetHealth).toHaveBeenCalledTimes(2));

    document.dispatchEvent(new Event('visibilitychange'));
    await vi.waitFor(() => expect(mockedGetHealth).toHaveBeenCalledTimes(3));

    visibility.mockReturnValue('hidden');
    document.dispatchEvent(new Event('visibilitychange'));
    await Promise.resolve();
    expect(mockedGetHealth).toHaveBeenCalledTimes(3);

    stopStaleClientDetector();
    visibility.mockRestore();
  });

  test('stop detaches the focus and visibility listeners', async () => {
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    startStaleClientDetector();
    await vi.waitFor(() => expect(mockedGetHealth).toHaveBeenCalledTimes(1));

    stopStaleClientDetector();
    window.dispatchEvent(new Event('focus'));
    document.dispatchEvent(new Event('visibilitychange'));
    await Promise.resolve();

    expect(mockedGetHealth).toHaveBeenCalledTimes(1);
    visibility.mockRestore();
  });

  test('stop clears the polling interval', () => {
    vi.useFakeTimers();
    const clearIntervalSpy = vi.spyOn(window, 'clearInterval');
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    startStaleClientDetector();
    stopStaleClientDetector();
    expect(clearIntervalSpy).toHaveBeenCalledTimes(1);
    clearIntervalSpy.mockRestore();
    vi.useRealTimers();
  });
});

describe('checkNow concurrency', () => {
  test('a second overlapping check is ignored', async () => {
    let resolveHealth!: (health: HealthResponse) => void;
    mockedGetHealth.mockReturnValue(
      new Promise<HealthResponse>((resolve) => {
        resolveHealth = resolve;
      }),
    );

    const first = checkNow();
    const second = checkNow();
    expect(mockedGetHealth).toHaveBeenCalledTimes(1);

    resolveHealth(healthBody({ version: '0.6.8' }));
    await Promise.all([first, second]);
    expect(mockedGetHealth).toHaveBeenCalledTimes(1);
  });
});

describe('checkNow — severities', () => {
  test('compatible: no notice, no reload', async () => {
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));

    await checkNow();

    expect(notices).toEqual([]);
    expect(mockedForceReload).not.toHaveBeenCalled();
  });

  test('below-floor with a clean tab: automatic reload is triggered', async () => {
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(
      healthBody({ version: '0.6.10', min_client_version: '0.6.10' }),
    );

    await checkNow();

    expect(mockedForceReload).toHaveBeenCalledTimes(1);
    expect(notices).toEqual([
      { kind: 'blocked', reason: 'below-floor', dirty: false, autoReloading: true },
    ]);
  });

  test('contract mismatch with a clean tab: automatic reload is triggered', async () => {
    mockedGetHealth.mockResolvedValue(healthBody({ api_contract_version: 'v2' }));

    await checkNow();

    expect(mockedForceReload).toHaveBeenCalledTimes(1);
  });

  test('below-floor with a dirty form: no silent reload, consent notice shown', async () => {
    const dirtyKey = nextDirtyKey('note');
    reportDirty(dirtyKey, true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(
      healthBody({ version: '0.6.10', min_client_version: '0.6.10' }),
    );

    await checkNow();

    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(notices).toEqual([
      { kind: 'blocked', reason: 'below-floor', dirty: true, autoReloading: false },
    ]);
    reportDirty(dirtyKey, false);
  });

  test('a block that appeared while dirty auto-reloads once the form is saved', async () => {
    const dirtyKey = nextDirtyKey('note');
    reportDirty(dirtyKey, true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(
      healthBody({ version: '0.6.10', min_client_version: '0.6.10' }),
    );

    startStaleClientDetector();
    await vi.waitFor(() => expect(notices.length).toBeGreaterThan(0));
    expect(mockedForceReload).not.toHaveBeenCalled();

    reportDirty(dirtyKey, false);

    await vi.waitFor(() => expect(mockedForceReload).toHaveBeenCalledTimes(1));
    expect(notices.at(-1)).toEqual({
      kind: 'blocked',
      reason: 'below-floor',
      dirty: false,
      autoReloading: true,
    });
    stopStaleClientDetector();
  });

  test('network error fails open: no notice, no reload', async () => {
    const { notices } = subscribe();
    mockedGetHealth.mockRejectedValue(new Error('offline'));

    await checkNow();

    expect(notices).toEqual([]);
    expect(mockedForceReload).not.toHaveBeenCalled();
  });

  test('update-available: no reload, but the service worker update check is kicked', async () => {
    const update = vi.fn(async () => {});
    vi.stubGlobal('navigator', {
      serviceWorker: {
        getRegistration: vi.fn(async () => ({ waiting: null, update })),
      },
    });
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.10' }));

    await checkNow();

    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(update).toHaveBeenCalledTimes(1);
    vi.unstubAllGlobals();
  });

  test('update-available does not kick an update when a worker is already waiting', async () => {
    const update = vi.fn(async () => {});
    vi.stubGlobal('navigator', {
      serviceWorker: {
        getRegistration: vi.fn(async () => ({ waiting: { postMessage: vi.fn() }, update })),
      },
    });
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.10' }));

    await checkNow();

    expect(update).not.toHaveBeenCalled();
    vi.unstubAllGlobals();
  });

  test('a block is cleared once the server reports compatible again', async () => {
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();
    expect(notices.length).toBe(1);

    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.8' }));
    await checkNow();
    expect(notices).toEqual([notices[0], { kind: 'none' }]);
  });

  test('an update-available result also clears a pending block', async () => {
    mockedRecentlyReloaded.mockReturnValue(true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();
    expect(notices.at(-1)?.kind).toBe('blocked');

    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.10' }));
    await checkNow();
    expect(notices.at(-1)).toEqual({ kind: 'none' });
  });

  test('a second automatic attempt stops reloading and shows the manual dialog', async () => {
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    const { notices } = subscribe();

    await checkNow();
    expect(mockedForceReload).toHaveBeenCalledTimes(1);

    await checkNow();
    expect(mockedForceReload).toHaveBeenCalledTimes(1);
    expect(notices.at(-1)).toEqual({
      kind: 'blocked',
      reason: 'below-floor',
      dirty: false,
      autoReloading: false,
    });
  });

  test('update-available is a no-op when the browser has no service worker API', async () => {
    vi.stubGlobal('navigator', {});
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.10' }));

    await expect(checkNow()).resolves.toBeUndefined();
    vi.unstubAllGlobals();
  });

  test('a failed service-worker update check is swallowed', async () => {
    vi.stubGlobal('navigator', {
      serviceWorker: {
        getRegistration: vi.fn(async () => ({
          waiting: null,
          update: vi.fn(async () => {
            throw new Error('offline');
          }),
        })),
      },
    });
    mockedGetHealth.mockResolvedValue(healthBody({ version: '0.6.10' }));

    await expect(checkNow()).resolves.toBeUndefined();
    vi.unstubAllGlobals();
  });
});

describe('loop guard and consent', () => {
  test('a second block right after a forced reload shows the manual dialog, no auto-loop', async () => {
    const { notices } = subscribe();
    mockedRecentlyReloaded.mockReturnValue(true);
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));

    await checkNow();

    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(notices).toEqual([
      { kind: 'blocked', reason: 'below-floor', dirty: false, autoReloading: false },
    ]);
  });

  test('dirty tab keeps dirty:true even during the reload cooldown', async () => {
    const dirtyKey = nextDirtyKey('note');
    reportDirty(dirtyKey, true);
    mockedRecentlyReloaded.mockReturnValue(true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));

    await checkNow();

    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(notices).toEqual([
      { kind: 'blocked', reason: 'below-floor', dirty: true, autoReloading: false },
    ]);
    reportDirty(dirtyKey, false);
  });

  test('dirty notice during cooldown does not reload when saved, next check shows manual dialog', async () => {
    const dirtyKey = nextDirtyKey('note');
    reportDirty(dirtyKey, true);
    mockedRecentlyReloaded.mockReturnValue(true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));

    startStaleClientDetector();
    await vi.waitFor(() => expect(notices.length).toBeGreaterThan(0));
    expect(notices.at(-1)).toEqual({
      kind: 'blocked',
      reason: 'below-floor',
      dirty: true,
      autoReloading: false,
    });

    reportDirty(dirtyKey, false);
    await Promise.resolve();
    expect(mockedForceReload).not.toHaveBeenCalled();

    await checkNow();
    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(notices.at(-1)).toEqual({
      kind: 'blocked',
      reason: 'below-floor',
      dirty: false,
      autoReloading: false,
    });
    stopStaleClientDetector();
  });

  test('dismissBlockedNotice suppresses further automatic reloads for a while', async () => {
    const { notices } = subscribe();
    // Loop-guard mode (an earlier reload did not converge) so the first block
    // is the manual dialog, not an auto-reload we would then have to subtract.
    mockedRecentlyReloaded.mockReturnValue(true);
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));

    await checkNow();
    expect(notices.at(-1)).toEqual({
      kind: 'blocked',
      reason: 'below-floor',
      dirty: false,
      autoReloading: false,
    });
    expect(mockedForceReload).not.toHaveBeenCalled();

    dismissBlockedNotice();
    expect(notices.at(-1)).toEqual({ kind: 'none' });

    await checkNow();
    expect(mockedForceReload).not.toHaveBeenCalled();
    expect(notices.at(-1)).toEqual({ kind: 'none' });
  });

  test('reloadBlockedClient always reloads, even with a dirty form (explicit consent)', async () => {
    const dirtyKey = nextDirtyKey('note');
    reportDirty(dirtyKey, true);
    const { notices } = subscribe();
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));

    await checkNow();
    expect(mockedForceReload).not.toHaveBeenCalled();

    reloadBlockedClient();
    expect(mockedForceReload).toHaveBeenCalledTimes(1);
    expect(notices.at(-1)).toEqual({ kind: 'none' });
    reportDirty(dirtyKey, false);
  });
});

describe('notice subscription', () => {
  test('a subscriber mounting after a block receives the current notice', async () => {
    mockedRecentlyReloaded.mockReturnValue(true);
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();

    const received: BlockNotice[] = [];
    onStaleClientNotice((notice) => received.push(notice));

    expect(received).toEqual([
      { kind: 'blocked', reason: 'below-floor', dirty: false, autoReloading: false },
    ]);
  });

  test('unsubscribing stops future notices', async () => {
    const received: BlockNotice[] = [];
    const unsubscribe = onStaleClientNotice((notice) => received.push(notice));
    unsubscribe();

    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();

    expect(received).toEqual([]);
  });

  test('unsubscribing a replaced listener leaves the current one active', async () => {
    const first: BlockNotice[] = [];
    const second: BlockNotice[] = [];
    const unsubscribeFirst = onStaleClientNotice((notice) => first.push(notice));
    onStaleClientNotice((notice) => second.push(notice));
    unsubscribeFirst();

    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();

    expect(first).toEqual([]);
    expect(second).toHaveLength(1);
  });

  test('reset clears the replayed notice', async () => {
    mockedRecentlyReloaded.mockReturnValue(true);
    mockedGetHealth.mockResolvedValue(healthBody({ min_client_version: '0.6.10' }));
    await checkNow();

    resetStaleClientDetectorForTest();
    const received: BlockNotice[] = [];
    onStaleClientNotice((notice) => received.push(notice));

    expect(received).toEqual([]);
  });
});
