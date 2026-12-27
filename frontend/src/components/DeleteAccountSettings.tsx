import DeleteForeverIcon from '@mui/icons-material/DeleteForever';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Divider,
  FormControl,
  InputLabel,
  MenuItem,
  Select,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router';
import { getCurrentUser } from '../api/admin';
import {
  type AccountDeletionCandidate,
  AccountDeletionRejectedError,
  AccountDeletionRequiresPromotionError,
  AccountDeletionRequiresReauthError,
  deleteOwnAccount,
  startOIDCReauth,
} from '../api/auth';
import { proveWithAnyPasskey } from '../api/webauthn';
import { logoutAndRedirect } from '../auth';
import { useOIDCConfig } from '../hooks/useOIDCConfig';
import { useSecondFactorStatus } from '../hooks/useSecondFactorStatus';
import { getErrorMessageOr } from '../utils/errorHandler';
import { isCeremonyCancelled, isWebAuthnSupported } from '../webauthnCeremony';
import AppDialog from './AppDialog';

// DeleteAccountSettings is the settings-page danger zone for issue #972:
// self-service account deletion. Mirrors TwoFactorSettings' shape (a
// dedicated card, a confirmation dialog gated on re-proof).
//
// Re-proof mirrors the codebase's convention for its most sensitive
// self-service actions: current password, plus a live second-factor proof
// (TOTP/recovery code or a passkey assertion) when any factor is enrolled
// (issue #4069). If the account is the only admin and other users exist, the
// backend responds 409 with a candidate list — the dialog stays open and
// grows a required "promote to admin" picker instead of closing.
//
// An account created by OIDC sign-in has no password (issue #4028): it signs
// in at the provider again, which returns here with ?oidc_reauth=ok|failed and
// an httpOnly proof cookie that DELETE /account reads.
export default function DeleteAccountSettings() {
  const { t } = useTranslation();

  const { state: secondFactorState, totpEnabled, hasPasskey } = useSecondFactorStatus();
  const { provider_name: providerName } = useOIDCConfig();
  const [searchParams, setSearchParams] = useSearchParams();
  const [returned] = useState(() => searchParams.get('oidc_reauth'));
  const [passwordless, setPasswordless] = useState(returned === 'ok');
  const [confirmed, setConfirmed] = useState(returned === 'ok');
  const [open, setOpen] = useState(returned !== null);
  const [password, setPassword] = useState('');
  const [totpCode, setTotpCode] = useState('');
  const [totpRequired, setTotpRequired] = useState(false);
  const [totpCodeUsed, setTotpCodeUsed] = useState(false);
  const [candidates, setCandidates] = useState<AccountDeletionCandidate[] | null>(null);
  const [promoteUserId, setPromoteUserId] = useState<number | ''>('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(() =>
    returned === 'failed' ? t('settings.deleteAccount.reauthFailed') : '',
  );
  const passwordRef = useRef<HTMLInputElement>(null);
  const totpInputRef = useRef<HTMLInputElement>(null);
  // MUI Select's inputRef is a handle whose focus() focuses the combobox.
  const promoteRef = useRef<HTMLInputElement>(null);
  const reauthRef = useRef<HTMLButtonElement>(null);
  const passkeyRef = useRef<HTMLButtonElement>(null);
  const submitRef = useRef<HTMLButtonElement>(null);
  const focusNextRef = useRef<React.RefObject<HTMLElement | null> | null>(null);

  // The buttons are disabled while busy, and the submit button can stay
  // disabled after a refusal, which drops focus. Once the request has settled,
  // put it on the control to act on next (issues #3989, #4023).
  useEffect(() => {
    if (busy || !focusNextRef.current) return;
    focusNextRef.current.current?.focus();
    focusNextRef.current = null;
  }, [busy]);

  useEffect(() => {
    getCurrentUser()
      .then((user) => setPasswordless(user.has_password === false))
      .catch(() => {
        // The password field stays; the server refuses with its own message.
      });
  }, []);

  // Drop the one-shot result so a reload does not reopen the dialog.
  useEffect(() => {
    if (!searchParams.has('oidc_reauth')) return;
    const next = new URLSearchParams(searchParams);
    next.delete('oidc_reauth');
    setSearchParams(next, { replace: true });
  }, [searchParams, setSearchParams]);

  const handleReauth = async () => {
    setBusy(true);
    setError('');
    try {
      window.location.assign(await startOIDCReauth());
    } catch (err) {
      setError(getErrorMessageOr(err, t('settings.deleteAccount.error')));
      focusNextRef.current = reauthRef;
      setBusy(false);
    }
  };

  const resetAndClose = () => {
    setOpen(false);
    setPassword('');
    setTotpCode('');
    setTotpRequired(false);
    setTotpCodeUsed(false);
    setCandidates(null);
    setPromoteUserId('');
    setError('');
  };

  const statusKnown = secondFactorState === 'ready';
  const showTotpCode =
    totpRequired || secondFactorState === 'error' || (statusKnown && (totpEnabled || hasPasskey));
  const requireTotpCode = totpRequired || (statusKnown && (totpEnabled || hasPasskey));

  const submitWithProof = async (proof: {
    totpCode?: string;
    assertion?: Record<string, unknown>;
    totpCodeSent?: boolean;
  }) => {
    setBusy(true);
    setError('');
    try {
      await deleteOwnAccount(
        passwordless ? undefined : password,
        passwordless ? undefined : proof.totpCode,
        promoteUserId === '' ? undefined : promoteUserId,
        proof.assertion,
      );
      await logoutAndRedirect();
    } catch (err) {
      if (err instanceof AccountDeletionRequiresPromotionError) {
        setCandidates(err.candidates);
        // A chosen account can be gone by the retry; keeping it would spend
        // another code on a choice the server will not accept.
        setPromoteUserId((id) => (err.candidates.some((c) => c.id === id) ? id : ''));
        // Issue #3989: the 409 consumed this one-time code. Clear it so the
        // next submit cannot reuse it, and say why in the field's help text.
        if (proof.totpCodeSent) {
          setTotpCode('');
          setTotpCodeUsed(true);
        }
        // With a code consumed, the cleared code field reads out why.
        focusNextRef.current = proof.totpCodeSent ? totpInputRef : promoteRef;
        setError('');
      } else if (err instanceof AccountDeletionRequiresReauthError) {
        setConfirmed(false);
        focusNextRef.current = reauthRef;
        setError(t('settings.deleteAccount.reauthExpired'));
      } else {
        setError(getErrorMessageOr(err, t('settings.deleteAccount.error')));
        const field = err instanceof AccountDeletionRejectedError ? err.field : undefined;
        if (field === 'totp_code') {
          setTotpRequired(true);
          focusNextRef.current = totpInputRef;
        } else {
          focusNextRef.current = field === 'current_password' ? passwordRef : submitRef;
        }
      }
    } finally {
      setBusy(false);
    }
  };

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const totpCodeSent = showTotpCode && totpCode.trim().length > 0;
    void submitWithProof({
      totpCode: totpCodeSent ? totpCode.trim() : undefined,
      totpCodeSent,
    });
  };

  const handlePasskeySubmit = async () => {
    setBusy(true);
    setError('');
    try {
      const { assertion } = await proveWithAnyPasskey();
      await submitWithProof({ assertion });
    } catch (err) {
      setError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : getErrorMessageOr(err, t('settings.deleteAccount.error')),
      );
      focusNextRef.current = passkeyRef;
      setBusy(false);
    }
  };

  const needsPromotion = candidates !== null;
  const canUsePasskey = hasPasskey && isWebAuthnSupported();
  const canSubmit =
    (passwordless ? confirmed : password.length > 0) &&
    (!requireTotpCode || totpCode.trim().length > 0) &&
    (!needsPromotion || promoteUserId !== '');

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
          <DeleteForeverIcon sx={{ mr: 1, color: 'error.main', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('settings.deleteAccount.title')}
          </Typography>
        </Box>
        <Divider sx={{ mb: 1.5 }} />
        <Stack spacing={1}>
          <Typography variant="body2" sx={{ color: 'text.secondary' }}>
            {t('settings.deleteAccount.description')}
          </Typography>
          <Box>
            <Button variant="outlined" color="error" size="small" onClick={() => setOpen(true)}>
              {t('settings.deleteAccount.deleteButton')}
            </Button>
          </Box>
        </Stack>
      </CardContent>

      <AppDialog open={open} onClose={() => !busy && resetAndClose()} maxWidth="xs" fullWidth>
        <form onSubmit={(p0) => void handleSubmit(p0)}>
          <Box sx={{ p: 3 }}>
            <Typography variant="h6" component="h2" sx={{ mb: 2 }}>
              {t('settings.deleteAccount.dialogTitle')}
            </Typography>
            <Stack spacing={1.5}>
              <Alert severity="warning" sx={{ py: 0 }}>
                {t('settings.deleteAccount.dialogWarning')}
              </Alert>
              {!passwordless && (
                <TextField
                  label={t('settings.deleteAccount.currentPasswordLabel')}
                  autoComplete="current-password"
                  type="password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  required
                  fullWidth
                  size="small"
                  autoFocus
                  inputRef={passwordRef}
                />
              )}
              {passwordless && confirmed && (
                <Alert severity="success" role="status" sx={{ py: 0 }}>
                  {t('settings.deleteAccount.reauthDone')}
                </Alert>
              )}
              {passwordless && !confirmed && (
                <>
                  <Typography variant="body2">
                    {t('settings.deleteAccount.reauthNotice', {
                      provider: providerName,
                    })}
                  </Typography>
                  <Button
                    ref={reauthRef}
                    variant="outlined"
                    onClick={() => void handleReauth()}
                    disabled={busy}
                  >
                    {t('settings.deleteAccount.reauthButton', {
                      provider: providerName,
                    })}
                  </Button>
                </>
              )}
              {showTotpCode && (
                <TextField
                  label={
                    requireTotpCode
                      ? t('settings.deleteAccount.totpCodeLabel')
                      : t('settings.deleteAccount.totpCodeOptionalLabel')
                  }
                  type="text"
                  inputMode="numeric"
                  value={totpCode}
                  inputRef={totpInputRef}
                  onChange={(e) => setTotpCode(e.target.value)}
                  required={requireTotpCode}
                  fullWidth
                  size="small"
                  helperText={
                    totpCodeUsed
                      ? t('settings.deleteAccount.totpCodeAgain')
                      : t('settings.deleteAccount.totpCodeHelp')
                  }
                />
              )}
              {canUsePasskey && (
                <Button
                  ref={passkeyRef}
                  variant="outlined"
                  onClick={() => void handlePasskeySubmit()}
                  disabled={busy || (passwordless ? !confirmed : password.length === 0)}
                >
                  {t('settings.secondFactorProof.usePasskey')}
                </Button>
              )}
              {needsPromotion && (
                <>
                  <Alert severity="info" role="status" sx={{ py: 0 }}>
                    {t('settings.deleteAccount.promotionNotice')}
                  </Alert>
                  <FormControl fullWidth size="small" required>
                    <InputLabel id="promote-user-label">
                      {t('settings.deleteAccount.promoteUserLabel')}
                    </InputLabel>
                    <Select
                      inputRef={promoteRef}
                      labelId="promote-user-label"
                      label={t('settings.deleteAccount.promoteUserLabel')}
                      value={promoteUserId}
                      onChange={(e) => setPromoteUserId(e.target.value as number)}
                    >
                      {candidates?.map((c) => (
                        <MenuItem key={c.id} value={c.id}>
                          {c.username}
                        </MenuItem>
                      ))}
                    </Select>
                  </FormControl>
                </>
              )}
              {error && (
                <Alert severity="error" sx={{ py: 0 }}>
                  {error}
                </Alert>
              )}
              <Stack direction="row" spacing={1} sx={{ justifyContent: 'flex-end', pt: 1 }}>
                <Button onClick={resetAndClose} disabled={busy}>
                  {t('common.cancel')}
                </Button>
                <Button
                  ref={submitRef}
                  type="submit"
                  variant="contained"
                  color="error"
                  disabled={busy || !canSubmit}
                >
                  {busy
                    ? t('settings.deleteAccount.deleting')
                    : t('settings.deleteAccount.confirmButton')}
                </Button>
              </Stack>
            </Stack>
          </Box>
        </form>
      </AppDialog>
    </Card>
  );
}
