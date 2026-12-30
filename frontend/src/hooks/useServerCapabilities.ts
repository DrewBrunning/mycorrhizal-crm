// Issue #4390: which features this server has turned on, from the
// `capabilities` list on /health. One successful answer is shared by every
// user of the hook until the page reloads; a failure is not kept, so the next
// user (or retry()) asks again.
import { useCallback, useEffect, useState } from 'react';
import { getHealth } from '../api/health';

export type ServerCapabilitiesStatus = 'loading' | 'ready' | 'error';

interface State {
  status: ServerCapabilitiesStatus;
  capabilities: readonly string[];
  /** /health answered but carried no `capabilities` list. Reported as an error. */
  capabilitiesMissing: boolean;
  error: unknown;
}

const LOADING: State = {
  status: 'loading',
  capabilities: [],
  capabilitiesMissing: false,
  error: null,
};

class MissingCapabilities extends Error {}

let cached: readonly string[] | null = null;
let inFlight: Promise<readonly string[]> | null = null;

function loadCapabilities(): Promise<readonly string[]> {
  inFlight ??= getHealth()
    .then(({ capabilities }) => {
      if (!capabilities) throw new MissingCapabilities();
      cached = capabilities;
      return capabilities;
    })
    .catch((err: unknown) => {
      inFlight = null;
      throw err;
    });
  return inFlight;
}

/** Forgets the shared answer. For tests. */
export function resetServerCapabilities(): void {
  cached = null;
  inFlight = null;
}

const ready = (capabilities: readonly string[]): State => ({
  ...LOADING,
  status: 'ready',
  capabilities,
});

export function useServerCapabilities() {
  const [state, setState] = useState<State>(() => (cached ? ready(cached) : LOADING));
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let cancelled = false;
    loadCapabilities().then(
      (capabilities) => {
        if (!cancelled) setState(ready(capabilities));
      },
      (error: unknown) => {
        if (cancelled) return;
        setState({
          ...LOADING,
          status: 'error',
          capabilitiesMissing: error instanceof MissingCapabilities,
          error,
        });
      },
    );
    return () => {
      cancelled = true;
    };
  }, [attempt]);

  const retry = useCallback(() => {
    setState(LOADING);
    setAttempt((n) => n + 1);
  }, []);

  const has = useCallback((token: string) => state.capabilities.includes(token), [state]);

  return {
    status: state.status,
    capabilitiesMissing: state.capabilitiesMissing,
    error: state.error,
    has,
    retry,
  };
}
