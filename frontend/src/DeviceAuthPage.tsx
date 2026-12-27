import { Alert, Box, Button, Stack, TextField, Typography } from '@mui/material';
import { type FormEvent, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router';
import { type DeviceAuthPending, decideDeviceAuth, verifyDeviceAuth } from './api/deviceAuth';
import { proveWithAnyPasskey } from './api/webauthn';
import Surface from './components/Surface';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useSecondFactorStatus } from './hooks/useSecondFactorStatus';
import { apiTokenScopeLabelKeys } from './utils/apiTokenScopeLabels';
import { getErrorMessage, isMissingFieldError } from './utils/errorHandler';
import { isCeremonyCancelled, isWebAuthnSupported } from './webauthnCeremony';

type Outcome = 'approved' | 'denied';

/** The code as the device shows it: letters only, upper case, XXXX-XXXX. */
export function formatUserCode(raw: string): string {
  const letters = raw.toUpperCase().replace(/[^A-Z]/g, '');
  return letters.length === 8 ? `${letters.slice(0, 4)}-${letters.slice(4)}` : letters;
}

/**
 * The web approval screen for RFC 8628 device authorization (issue #3440).
 * A native client shows its user a short code; the signed-in user enters it
 * here, sees the name the device gave itself, and approves or denies it.
 * Approving hands that device a long-lived API token, so it needs the current
 * password and, when any second factor is enrolled, an authenticator/recovery
 * code or a passkey assertion (issue #4069).
 */
export default function DeviceAuthPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('deviceAuth.title'));
  const [searchParams] = useSearchParams();
  const [userCode, setUserCode] = useState(searchParams.get('user_code') ?? '');
  const [pending, setPending] = useState<DeviceAuthPending | null>(null);
  const [password, setPassword] = useState('');
  const [otp, setOtp] = useState('');
  const { state: secondFactorState, totpEnabled, hasPasskey } = useSecondFactorStatus();
  const [codeRequired, setCodeRequired] = useState(false);
  const [outcome, setOutcome] = useState<{ status: Outcome; name: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const otpRef = useRef<HTMLInputElement>(null);
  const focusOtpRef = useRef(false);

  useEffect(() => {
    if (!busy && focusOtpRef.current) {
      focusOtpRef.current = false;
      otpRef.current?.focus();
    }
  }, [busy, codeRequired]);

  const statusKnown = secondFactorState === 'ready';
  const showOtp =
    codeRequired || secondFactorState === 'error' || (statusKnown && (totpEnabled || hasPasskey));
  const requireOtp = codeRequired || (statusKnown && (totpEnabled || hasPasskey));
  const canUsePasskey = hasPasskey && isWebAuthnSupported();

  const lookUp = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      setPending(await verifyDeviceAuth(userCode.trim()));
    } catch (err) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const decide = async (decision: 'approve' | 'deny', assertion?: Record<string, unknown>) => {
    setBusy(true);
    setError(null);
    try {
      const res = await decideDeviceAuth(
        decision === 'approve'
          ? {
              user_code: userCode.trim(),
              decision,
              current_password: password,
              ...(assertion ? { assertion } : { code: otp.trim() }),
            }
          : { user_code: userCode.trim(), decision },
      );
      setOutcome({ status: res.status, name: res.name });
      setPassword('');
      setOtp('');
    } catch (err) {
      if (isMissingFieldError(err, 'code')) {
        setCodeRequired(true);
        focusOtpRef.current = true;
      }
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const approveWithPasskey = async () => {
    setBusy(true);
    setError(null);
    try {
      const { assertion } = await proveWithAnyPasskey();
      await decide('approve', assertion);
    } catch (err) {
      setError(isCeremonyCancelled(err) ? t('settings.passkeys.cancelled') : getErrorMessage(err));
      setBusy(false);
    }
  };

  return (
    <Box sx={{ maxWidth: 520, mx: 'auto' }}>
      <Typography variant="h4" component="h1" gutterBottom>
        {t('deviceAuth.title')}
      </Typography>
      <Surface>
        {error && (
          <Alert severity="error" sx={{ mb: 2 }}>
            {error}
          </Alert>
        )}

        {outcome ? (
          <Alert severity={outcome.status === 'approved' ? 'success' : 'info'}>
            {outcome.status === 'approved'
              ? t('deviceAuth.approved', { name: outcome.name })
              : t('deviceAuth.denied')}
          </Alert>
        ) : pending ? (
          <Stack spacing={2}>
            <Typography>{t('deviceAuth.asking', { name: pending.name })}</Typography>
            <Typography>
              {t('deviceAuth.checkCode')}{' '}
              <Box component="strong" sx={{ fontFamily: 'monospace', letterSpacing: 2 }}>
                {formatUserCode(userCode)}
              </Box>
            </Typography>
            <Box>
              <Typography>{t('deviceAuth.access')}</Typography>
              <Box component="ul" sx={{ my: 0.5 }}>
                {apiTokenScopeLabelKeys(pending.scopes).map((key) => (
                  <li key={key}>{t(key)}</li>
                ))}
              </Box>
            </Box>
            <Alert severity="warning">{t('deviceAuth.warning')}</Alert>
            <TextField
              label={t('deviceAuth.currentPassword')}
              type="password"
              autoComplete="current-password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              helperText={t('deviceAuth.passwordHelp')}
            />
            {showOtp && (
              <TextField
                label={
                  requireOtp
                    ? t('deviceAuth.authenticatorCode')
                    : t('deviceAuth.authenticatorCodeOptional')
                }
                autoComplete="one-time-code"
                inputMode="numeric"
                value={otp}
                inputRef={otpRef}
                required={requireOtp}
                onChange={(e) => setOtp(e.target.value)}
              />
            )}
            {canUsePasskey && (
              <Button variant="outlined" onClick={() => void approveWithPasskey()} disabled={busy}>
                {t('settings.secondFactorProof.usePasskey')}
              </Button>
            )}
            <Stack direction="row" spacing={1} sx={{ justifyContent: 'flex-end' }}>
              <Button onClick={() => void decide('deny')} disabled={busy}>
                {t('deviceAuth.deny')}
              </Button>
              <Button variant="contained" onClick={() => void decide('approve')} disabled={busy}>
                {t('deviceAuth.approve')}
              </Button>
            </Stack>
          </Stack>
        ) : (
          <Box component="form" onSubmit={(e) => void lookUp(e)}>
            <Stack spacing={2}>
              <Typography>{t('deviceAuth.intro')}</Typography>
              <TextField
                label={t('deviceAuth.codeLabel')}
                value={userCode}
                onChange={(e) => setUserCode(e.target.value)}
                autoComplete="off"
                slotProps={{ htmlInput: { autoCapitalize: 'characters', spellCheck: false } }}
              />
              <Box sx={{ display: 'flex', justifyContent: 'flex-end' }}>
                <Button type="submit" variant="contained" disabled={busy || userCode.trim() === ''}>
                  {t('deviceAuth.continue')}
                </Button>
              </Box>
            </Stack>
          </Box>
        )}
      </Surface>
    </Box>
  );
}
