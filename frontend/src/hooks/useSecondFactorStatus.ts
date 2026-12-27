import { useCallback, useEffect, useRef, useState } from 'react';
import { getTwoFactorStatus } from '../api/users';
import { listPasskeys } from '../api/webauthn';

export type SecondFactorStatusState = 'loading' | 'ready' | 'error';

export interface SecondFactorStatus {
  state: SecondFactorStatusState;
  totpEnabled: boolean;
  hasPasskey: boolean;
  refresh: () => Promise<void>;
}

const SECOND_FACTOR_CHANGED_EVENT = 'mycorrhizal:second-factor-changed';

/**
 * Shared account second-factor state (issue #4121): TOTP status plus whether
 * any passkey is enrolled, kept current across account-security surfaces.
 *
 * A failed reload reports `error` and clears the cached flags rather than
 * keeping a stale value as if it were current; callers treat the state as
 * unknown and let the server decide whether a code is required.
 */
export function useSecondFactorStatus(): SecondFactorStatus {
  const [state, setState] = useState<SecondFactorStatusState>('loading');
  const [totpEnabled, setTotpEnabled] = useState(false);
  const [hasPasskey, setHasPasskey] = useState(false);
  const latest = useRef(0);

  const refresh = useCallback(async () => {
    const id = ++latest.current;
    try {
      const [status, passkeys] = await Promise.all([getTwoFactorStatus(), listPasskeys()]);
      if (id !== latest.current) return;
      setTotpEnabled(Boolean(status.enabled));
      setHasPasskey(passkeys.length > 0);
      setState('ready');
    } catch {
      if (id !== latest.current) return;
      setTotpEnabled(false);
      setHasPasskey(false);
      setState('error');
    }
  }, []);

  useEffect(() => {
    void refresh();
    const onSecondFactorChanged = () => {
      void refresh();
    };
    window.addEventListener(SECOND_FACTOR_CHANGED_EVENT, onSecondFactorChanged);
    return () => {
      latest.current += 1;
      window.removeEventListener(SECOND_FACTOR_CHANGED_EVENT, onSecondFactorChanged);
    };
  }, [refresh]);

  return { state, totpEnabled, hasPasskey, refresh };
}
