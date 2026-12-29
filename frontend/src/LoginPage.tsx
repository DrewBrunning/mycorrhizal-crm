import KeyIcon from '@mui/icons-material/Key';
import { Alert, Box, Button, Divider, Paper, Stack, TextField, Typography } from '@mui/material';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router';
import { notifySessionRestored } from './api/sessionExpiry';
import {
  consumeOidcReturnPath,
  isAuthenticated,
  login2FA,
  loginUser,
  loginWithPasskey,
  loginWithPasskeyPasswordless,
  startOidcLogin,
} from './auth';
import BrandLogo from './components/BrandLogo';
import ForgotPasswordDialog from './components/ForgotPasswordDialog';
import { initializeDateFormatFromBackend } from './DateFormatProvider';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useErrorAlertFocus } from './hooks/useErrorAlertFocus';
import { useOIDCConfig } from './hooks/useOIDCConfig';
import { useServerCapabilities } from './hooks/useServerCapabilities';
import i18n from './i18n/config';
import { requestPasskeyOffer } from './passkeyOffer';
import { initializeTimeFormatFromBackend } from './timeFormat';
import { getErrorMessageOr } from './utils/errorHandler';
import { safeReturnPath } from './utils/returnPath';
import { isCeremonyCancelled, isWebAuthnSupported } from './webauthnCeremony';

type LoginPageProps = {
  setToken?: (token: string | null) => void;
};

const OIDC_ERROR_MAP: Record<string, string> = {
  oidc_denied: 'login.oidcDenied',
  oidc_no_account: 'login.oidcNoAccount',
  oidc_no_email: 'login.oidcNoEmail',
  oidc_error: 'login.oidcError',
  // GHSA-vc54-fx27-hrjw: email-linking refused onto a 2FA account, and the
  // native client's fail-closed step-up code (shared so the web shows it too).
  oidc_link_requires_sign_in: 'login.oidcLinkRequiresSignIn',
  oidc_second_factor_required: 'login.oidcSecondFactorRequired',
};

export default function LoginPage({ setToken }: LoginPageProps) {
  const { t } = useTranslation();
  useDocumentTitle(t('login.title'));
  const [searchParams] = useSearchParams();
  const location = useLocation();
  const locationPath = `${location.pathname}${location.search}${location.hash}`;
  const [identifier, setIdentifier] = useState('');
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  // GHSA-vc54-fx27-hrjw: a single-factor SSO sign-in to an account with a
  // local second factor is redirected here with ?second_factor=<methods> and
  // a 2fa_pending cookie, so the page opens on the 2FA step directly.
  const ssoSecondFactor = searchParams.get('second_factor');
  const ssoMethods = ssoSecondFactor === null ? null : ssoSecondFactor.split(',');
  // N8: "credentials" → password verified, waiting on the 2FA code.
  const [step, setStep] = useState<'credentials' | 'twoFactor'>(
    ssoMethods ? 'twoFactor' : 'credentials',
  );
  // Issue #594: a passkey is an alternative action inside the twoFactor step,
  // offered only when the account has one enrolled (/login's `methods`).
  const [passkeyAvailable, setPasskeyAvailable] = useState(
    () => Boolean(ssoMethods?.includes('webauthn')) && isWebAuthnSupported(),
  );
  // #192: moves keyboard focus to the error Alert whenever a new one is
  // reported (including an OIDC redirect error present on first load) --
  // see useErrorAlertFocus for why a plain useState+useEffect isn't enough.
  const { error, setError, errorRef } = useErrorAlertFocus(() => {
    const oidcError = searchParams.get('error');
    return oidcError && OIDC_ERROR_MAP[oidcError] ? t(OIDC_ERROR_MAP[oidcError]) : '';
  });
  const [loading, setLoading] = useState(false);
  const [forgotOpen, setForgotOpen] = useState(false);
  const navigate = useNavigate();
  const oidcConfig = useOIDCConfig();
  const passwordlessPasskeyAvailable = isWebAuthnSupported();
  // Issue #4390: without email the server cannot send a reset link. Hidden
  // only when /health says so; an unreachable /health keeps the button.
  const server = useServerCapabilities();
  const passwordResetAvailable =
    server.status === 'error' || (server.status === 'ready' && server.has('password_reset'));

  const finishLogin = async (
    {
      language,
      date_format,
      time_format,
    }: {
      language?: string;
      date_format?: string;
      time_format?: string;
    },
    // A password (or password + code) sign-in queues the one-time passkey
    // offer the app shell shows (PasskeyEnrollmentOffer); a passkey sign-in
    // already has one.
    offerPasskey = false,
  ) => {
    if (offerPasskey) requestPasskeyOffer();
    // Signal that user is now authenticated (token is in httpOnly cookie)
    if (setToken) setToken(isAuthenticated() ? 'authenticated' : null);

    // Sync language preference from backend if available
    if (language && language !== i18n.language) {
      void i18n.changeLanguage(language);
    }

    // Sync date format preference from backend
    initializeDateFormatFromBackend(date_format);
    initializeTimeFormatFromBackend(time_format);

    // Issue #1793: a successful sign-in from the routed form clears the
    // app-shell session-expired notice too (the modal gate does the same).
    notifySessionRestored();

    // Issue #3748: return to the page that rendered this login form (for
    // example /device?user_code=...), or to a validated OIDC return path that
    // survived the full-page round trip. safeReturnPath blocks open redirects.
    const returnPath = consumeOidcReturnPath() ?? safeReturnPath(locationPath);
    void navigate(returnPath);
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    setError('');
    try {
      const result = await loginUser(identifier, password);
      if (result.two_factor_required) {
        setStep('twoFactor');
        setCode('');
        setPasskeyAvailable(Boolean(result.methods?.includes('webauthn')) && isWebAuthnSupported());
        return;
      }
      await finishLogin(result, true);
    } catch (err) {
      const errorMessage = getErrorMessageOr(err, t('login.loginFailed'));
      setError(errorMessage);
    } finally {
      setLoading(false);
    }
  };

  const handleCodeSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setLoading(true);
    setError('');
    try {
      const result = await login2FA(code.trim());
      await finishLogin(result, true);
    } catch (err) {
      // login2FA throws the localized reason, the lockout text, or its own
      // translated "Invalid code" fallback; show it as-is so a locked-out user
      // sees the lockout text, not a generic "invalid code" that invites guessing.
      const errorMessage = getErrorMessageOr(err, t('login.invalidCode'));
      setError(errorMessage);
    } finally {
      setLoading(false);
    }
  };

  const passkeyErrorMessage = (err: unknown, cancelledKey: string, failedKey: string) =>
    // A dismissed browser prompt is not a failure worth alarming about; the
    // fallback names the form still on screen (a code field or the password
    // form).
    // form). A browser DOMException's own text is English, so only a
    // server/translated message replaces the fallback (#2920).
    isCeremonyCancelled(err) ? t(cancelledKey) : getErrorMessageOr(err, t(failedKey));

  const handlePasskey = async () => {
    setLoading(true);
    setError('');
    try {
      const result = await loginWithPasskey();
      await finishLogin(result);
    } catch (err) {
      setError(passkeyErrorMessage(err, 'login.passkeyCancelled', 'login.passkeyFailed'));
    } finally {
      setLoading(false);
    }
  };

  const handlePasswordlessPasskey = async () => {
    setLoading(true);
    setError('');
    try {
      const result = await loginWithPasskeyPasswordless();
      await finishLogin(result);
    } catch (err) {
      setError(passkeyErrorMessage(err, 'login.passkeyLoginCancelled', 'login.passkeyLoginFailed'));
    } finally {
      setLoading(false);
    }
  };

  const backToCredentials = () => {
    setStep('credentials');
    setError('');
  };

  return (
    <Box sx={{ maxWidth: 400, mx: 'auto', mt: 8 }}>
      <Paper sx={{ p: 4 }}>
        <Box sx={{ display: 'flex', justifyContent: 'center' }}>
          <BrandLogo height={150} />
        </Box>
        {step === 'twoFactor' ? (
          <>
            <Typography
              variant="h5"
              component="h1"
              sx={{
                mb: 1,
              }}
            >
              {t('login.twoFactorTitle')}
            </Typography>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
                mb: 2,
              }}
            >
              {ssoMethods
                ? t('login.oidcSecondFactorDescription')
                : t('login.twoFactorDescription')}
            </Typography>
            <form onSubmit={(p0) => void handleCodeSubmit(p0)}>
              <Stack spacing={2}>
                <TextField
                  label={t('login.twoFactorCode')}
                  autoComplete="one-time-code"
                  type="text"
                  value={code}
                  onChange={(e) => setCode(e.target.value)}
                  required
                  fullWidth
                  autoFocus
                  error={Boolean(error)}
                  slotProps={{
                    htmlInput: { 'aria-describedby': error ? 'login-error' : undefined },
                  }}
                />
                {error && (
                  <Alert severity="error" id="login-error" ref={errorRef} tabIndex={-1}>
                    {error}
                  </Alert>
                )}
                <Button type="submit" variant="contained" color="primary" disabled={loading}>
                  {loading ? t('login.loggingIn') : t('login.loginButton')}
                </Button>
                {passkeyAvailable && (
                  <Button
                    variant="outlined"
                    color="primary"
                    startIcon={<KeyIcon />}
                    onClick={() => void handlePasskey()}
                    disabled={loading}
                  >
                    {t('login.passkeyOption')}
                  </Button>
                )}
                {/* #187: these were color="secondary" (lichen, ~2.6:1 on the
                    login card) — the audit's worst contrast failure. Primary
                    (mycelium, 8.26:1) keeps a brand accent and passes AA. */}
                <Button
                  variant="text"
                  color="primary"
                  onClick={backToCredentials}
                  disabled={loading}
                >
                  {t('login.backToCredentials')}
                </Button>
              </Stack>
            </form>
          </>
        ) : (
          <>
            <Typography
              variant="h5"
              component="h1"
              sx={{
                mb: 2,
              }}
            >
              {t('login.title')}
            </Typography>
            <form onSubmit={(p0) => void handleSubmit(p0)}>
              <Stack spacing={2}>
                <TextField
                  label={t('login.identifier')}
                  autoComplete="username"
                  type="text"
                  value={identifier}
                  onChange={(e) => setIdentifier(e.target.value)}
                  required
                  fullWidth
                  error={Boolean(error)}
                  slotProps={{
                    htmlInput: { 'aria-describedby': error ? 'login-error' : undefined },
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
                    htmlInput: { 'aria-describedby': error ? 'login-error' : undefined },
                  }}
                />
                {error && (
                  <Alert severity="error" id="login-error" ref={errorRef} tabIndex={-1}>
                    {error}
                  </Alert>
                )}
                <Button type="submit" variant="contained" color="primary" disabled={loading}>
                  {loading ? t('login.loggingIn') : t('login.loginButton')}
                </Button>
                {passwordResetAvailable && (
                  <Button variant="text" color="primary" onClick={() => setForgotOpen(true)}>
                    {t('login.forgotPassword')}
                  </Button>
                )}
                {!oidcConfig.registration_disabled && (
                  <Button component={Link} to="/register" color="primary" variant="text">
                    {t('login.noAccount')}
                  </Button>
                )}
                {(passwordlessPasskeyAvailable || oidcConfig.enabled) && (
                  <Divider>{t('login.orSeparator')}</Divider>
                )}
                {passwordlessPasskeyAvailable && (
                  <Button
                    variant="outlined"
                    color="primary"
                    startIcon={<KeyIcon />}
                    onClick={() => void handlePasswordlessPasskey()}
                    disabled={loading}
                  >
                    {t('login.passkeyLogin')}
                  </Button>
                )}
                {oidcConfig.enabled && (
                  <Button
                    variant="outlined"
                    color="primary"
                    onClick={() => {
                      startOidcLogin(locationPath);
                    }}
                  >
                    {t('login.ssoButton', { provider: oidcConfig.provider_name })}
                  </Button>
                )}
              </Stack>
            </form>
          </>
        )}
      </Paper>
      <ForgotPasswordDialog open={forgotOpen} onClose={() => setForgotOpen(false)} />
    </Box>
  );
}
