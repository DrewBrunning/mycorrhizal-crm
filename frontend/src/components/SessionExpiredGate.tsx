import {
  Alert,
  Box,
  Button,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { type FormEvent, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  notifySessionRestored,
  onSessionExpired,
  onSessionSignInRequest,
  type SessionExpiryMode,
} from '../api/sessionExpiry';
import {
  clearCachedUserInfo,
  getCachedUserId,
  login2FA,
  loginUser,
  logoutAndRedirect,
  startOidcLogin,
} from '../auth';
import { releaseBeforeUnloadGuards } from '../hooks/useBeforeUnloadGuard';
import { useErrorAlertFocus } from '../hooks/useErrorAlertFocus';
import { useOIDCConfig } from '../hooks/useOIDCConfig';
import { getErrorMessageOr } from '../utils/errorHandler';
import { clearAllSessionDrafts } from '../utils/sessionDraftStorage';
import AppDialog from './AppDialog';

type ReauthStep = 'credentials' | 'twoFactor';

// Issue #557: the in-app replacement for the old `window.location.href =
// '/login'` hard redirect on a 401. Mounted once at the very root of the
// tree (src/index.tsx), outside the app's own <ErrorBoundary>, so it keeps
// working even if the routed page underneath has crashed or been navigated
// away from -- the two other cases #557 calls out as losing work the same
// way a hard redirect does.
//
// notifySessionExpired's 'passive' mode (a background GET 401'd) shows the
// non-modal <SessionExpiredNotice> at the top of the app content (issue
// #1793), so it never steals focus from whatever the user is doing.
// 'blocking' mode (a mutation 401'd -- the user is actively waiting on a
// Save/Delete/Confirm that did not go through) opens this modal immediately.
// Either can be resolved in place by signing back in, which only refreshes the
// httpOnly auth cookie -- nothing in the React tree remounts, so whatever the
// user had open survives.
export default function SessionExpiredGate() {
  const { t } = useTranslation();
  const oidcConfig = useOIDCConfig();
  const [dialogOpen, setDialogOpen] = useState(false);
  const [step, setStep] = useState<ReauthStep>('credentials');
  const [identifier, setIdentifier] = useState('');
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [loading, setLoading] = useState(false);
  const previousUserIdRef = useRef<number | null>(null);
  const { error, setError, errorRef } = useErrorAlertFocus();

  useEffect(() => {
    const offExpired = onSessionExpired(({ mode }: { mode: SessionExpiryMode }) => {
      if (mode === 'blocking') {
        setDialogOpen(true);
      }
    });
    const offSignIn = onSessionSignInRequest(() => setDialogOpen(true));
    return () => {
      offExpired();
      offSignIn();
    };
  }, []);

  const resetForm = () => {
    setStep('credentials');
    setIdentifier('');
    setPassword('');
    setCode('');
    setError('');
    setLoading(false);
  };

  const handleAuthenticated = () => {
    const previousUserId = previousUserIdRef.current;
    const newUserId = getCachedUserId();
    setDialogOpen(false);
    resetForm();
    if (newUserId === null) {
      // Sign-in succeeded but /users/me failed: identity is unknown. Drop the
      // previous account's cache and go to the login page (#4150).
      clearCachedUserInfo();
      clearAllSessionDrafts();
      releaseBeforeUnloadGuards();
      window.location.replace('/login');
      return;
    }
    if (previousUserId !== null && previousUserId === newUserId) {
      notifySessionRestored();
      return;
    }
    // A different account (or an unknown previous one): discard the first
    // user's drafts and reload the whole app so no page state, module store or
    // in-flight request survives for the new user.
    clearAllSessionDrafts();
    releaseBeforeUnloadGuards();
    window.location.replace('/');
  };

  // "Not now": close the modal without signing in. The 401 that triggered it
  // already failed and stays failed -- this only stops asking right this
  // second. The banner stays up so the user can come back to it once they've
  // finished what they were doing; if they take another mutating action
  // before then, that 401 reopens the modal on its own.
  const handleNotNow = () => {
    setDialogOpen(false);
    resetForm();
  };

  const handleCredentialsSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setLoading(true);
    setError('');
    try {
      previousUserIdRef.current = getCachedUserId();
      const result = await loginUser(identifier, password);
      if (result.two_factor_required) {
        setStep('twoFactor');
        setCode('');
        return;
      }
      handleAuthenticated();
    } catch (err) {
      setError(getErrorMessageOr(err, t('login.loginFailed')));
    } finally {
      setLoading(false);
    }
  };

  const handleCodeSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setLoading(true);
    setError('');
    try {
      await login2FA(code.trim());
      handleAuthenticated();
    } catch (err) {
      const rawMessage = getErrorMessageOr(err, '');
      setError(rawMessage === 'Invalid code' ? t('login.invalidCode') : rawMessage);
    } finally {
      setLoading(false);
    }
  };

  return (
    <>
      <AppDialog open={dialogOpen} onClose={handleNotNow} maxWidth="xs" fullWidth>
        <DialogTitle>{t('sessionExpired.title')}</DialogTitle>
        <DialogContent>
          <Stack spacing={2}>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t('sessionExpired.description')}
            </Typography>

            {step === 'twoFactor' ? (
              <form onSubmit={(p0) => void handleCodeSubmit(p0)}>
                <Stack spacing={2}>
                  <Typography variant="body2" sx={{ color: 'text.secondary' }}>
                    {t('login.twoFactorDescription')}
                  </Typography>
                  <TextField
                    label={t('login.twoFactorCode')}
                    value={code}
                    onChange={(e) => setCode(e.target.value)}
                    required
                    fullWidth
                    autoFocus
                    error={Boolean(error)}
                    slotProps={{
                      htmlInput: {
                        'aria-describedby': error ? 'session-expired-error' : undefined,
                      },
                    }}
                  />
                  {error && (
                    <Alert severity="error" id="session-expired-error" ref={errorRef} tabIndex={-1}>
                      {error}
                    </Alert>
                  )}
                  <Button type="submit" variant="contained" disabled={loading}>
                    {loading ? t('login.loggingIn') : t('login.loginButton')}
                  </Button>
                </Stack>
              </form>
            ) : (
              <form onSubmit={(p0) => void handleCredentialsSubmit(p0)}>
                <Stack spacing={2}>
                  <TextField
                    label={t('login.identifier')}
                    autoComplete="username"
                    value={identifier}
                    onChange={(e) => setIdentifier(e.target.value)}
                    required
                    fullWidth
                    autoFocus
                    error={Boolean(error)}
                    slotProps={{
                      htmlInput: {
                        'aria-describedby': error ? 'session-expired-error' : undefined,
                      },
                    }}
                  />
                  <TextField
                    label={t('login.password')}
                    autoComplete="current-password"
                    type="password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    required
                    fullWidth
                    error={Boolean(error)}
                    slotProps={{
                      htmlInput: {
                        'aria-describedby': error ? 'session-expired-error' : undefined,
                      },
                    }}
                  />
                  {error && (
                    <Alert severity="error" id="session-expired-error" ref={errorRef} tabIndex={-1}>
                      {error}
                    </Alert>
                  )}
                  <Button type="submit" variant="contained" disabled={loading}>
                    {loading ? t('login.loggingIn') : t('sessionExpired.signIn')}
                  </Button>
                  {oidcConfig.enabled && (
                    <>
                      <Divider>{t('login.orSeparator')}</Divider>
                      <Button
                        variant="outlined"
                        onClick={() => {
                          startOidcLogin();
                        }}
                      >
                        {t('sessionExpired.ssoButton', { provider: oidcConfig.provider_name })}
                      </Button>
                    </>
                  )}
                </Stack>
              </form>
            )}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Box sx={{ flex: 1 }} />
          <Button onClick={handleNotNow} disabled={loading}>
            {t('sessionExpired.notNow')}
          </Button>
          <Button onClick={() => void logoutAndRedirect()} disabled={loading}>
            {t('sessionExpired.logOut')}
          </Button>
        </DialogActions>
      </AppDialog>
    </>
  );
}
