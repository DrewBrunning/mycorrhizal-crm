import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import VerifiedUserIcon from '@mui/icons-material/VerifiedUser';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { QRCodeSVG } from 'qrcode.react';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  confirmTwoFactor,
  disableTwoFactor,
  regenerateRecoveryCodes,
  setupTwoFactor,
} from '../api/users';
import { proveWithAnyPasskey, type SecondFactorProof } from '../api/webauthn';
import { useSnackbar } from '../context/SnackbarContext';
import { useSecondFactorStatus } from '../hooks/useSecondFactorStatus';
import { copyToClipboard } from '../utils/clipboard';
import { getErrorMessage, getErrorMessageOr, isMissingFieldError } from '../utils/errorHandler';
import { isCeremonyCancelled, isWebAuthnSupported } from '../webauthnCeremony';
import AppDialog from './AppDialog';
import LoadError from './LoadError';
import SecondFactorProofDialog from './SecondFactorProofDialog';
import Surface from './Surface';

// TwoFactorSettings is the settings-page card for N8 (issue #158): enroll,
// disable, and regenerate recovery codes for TOTP two-factor auth.
//
// Enrollment is a small wizard: setup mints a secret (shown as QR + manual
// key), the user enters a live code to confirm, and the recovery codes are
// shown exactly once.
//
// A passkey-only account already holds a second factor, so starting TOTP
// enrollment there first asks for a live proof (issue #1337): a recovery code or
// an assertion from one of its passkeys.
export default function TwoFactorSettings() {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();

  const {
    state: statusState,
    totpEnabled: enabled,
    hasPasskey,
    refresh: refreshStatus,
  } = useSecondFactorStatus();

  // Enrollment wizard state.
  const [setupOpen, setSetupOpen] = useState(false);
  const [setupSecret, setSetupSecret] = useState('');
  const [setupUrl, setSetupUrl] = useState('');
  const [confirmCode, setConfirmCode] = useState('');
  const [enrolling, setEnrolling] = useState(false);
  const [setupError, setSetupError] = useState('');
  const [recoveryCodes, setRecoveryCodes] = useState<string[] | null>(null);
  const [copied, setCopied] = useState(false);

  // Enrollment proof for accounts that already hold a passkey (issue #1337).
  const [proofOpen, setProofOpen] = useState(false);
  const [proofBusy, setProofBusy] = useState(false);
  const [proofError, setProofError] = useState('');

  // Recovery-code regeneration with a passkey available (issue #1354): the
  // proof dialog offers a code or a passkey assertion.
  const [regenOpen, setRegenOpen] = useState(false);
  const [regenBusy, setRegenBusy] = useState(false);
  const [regenError, setRegenError] = useState('');

  // Code-prompt dialog (disable / regenerate).
  const [action, setAction] = useState<'disable' | 'regenerate' | null>(null);
  const [actionCode, setActionCode] = useState('');
  const [actionBusy, setActionBusy] = useState(false);
  const [actionError, setActionError] = useState('');

  const handleStartSetup = async (proof?: SecondFactorProof) => {
    setEnrolling(true);
    setSetupError('');
    try {
      const result = await setupTwoFactor(proof);
      setSetupSecret(result.secret);
      setSetupUrl(result.otpauth_url);
      setConfirmCode('');
      setSetupOpen(true);
      return '';
    } catch (err) {
      const message = getErrorMessageOr(err, t('settings.twoFactor.setupError'));
      setSetupError(message);
      if (isMissingFieldError(err, 'code')) {
        // The status said no proof was needed, but the server disagrees
        // (issue #4121): open the proof dialog so the required code can be
        // entered without losing the attempt.
        setProofError(message);
        setProofOpen(true);
      }
      return message;
    } finally {
      setEnrolling(false);
    }
  };

  const startSetup = () => {
    if (hasPasskey) {
      setProofError('');
      setProofOpen(true);
      return;
    }
    void handleStartSetup();
  };

  // The proof dialog closes only once setup succeeded; a rejected proof stays
  // in it with the server's message.
  const submitProof = async (getProof: () => Promise<SecondFactorProof>) => {
    setProofBusy(true);
    setProofError('');
    try {
      const proof = await getProof();
      const failure = await handleStartSetup(proof);
      if (failure) {
        setProofError(failure);
      } else {
        setProofOpen(false);
      }
    } catch (err) {
      setProofError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : t('settings.passkeys.invalidProof'),
      );
    } finally {
      setProofBusy(false);
    }
  };

  const handleConfirm = async (e: React.FormEvent) => {
    e.preventDefault();
    setEnrolling(true);
    setSetupError('');
    try {
      const result = await confirmTwoFactor(confirmCode.trim());
      setSetupOpen(false);
      setSetupSecret('');
      setSetupUrl('');
      setConfirmCode('');
      setRecoveryCodes(result.recovery_codes);
      setCopied(false);
      window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
      showSuccess(t('settings.twoFactor.enableSuccess'));
    } catch (err) {
      setSetupError(getErrorMessageOr(err, t('settings.twoFactor.invalidCode')));
    } finally {
      setEnrolling(false);
    }
  };

  const handleCopyCodes = async () => {
    if (!recoveryCodes) return;
    if (!(await copyToClipboard(recoveryCodes.join('\n')))) {
      setCopied(false);
      showError(t('common.copyFailed'));
      return;
    }
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  const openAction = (which: 'disable' | 'regenerate') => {
    setAction(which);
    setActionCode('');
    setActionError('');
  };

  const submitAction = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!action) return;
    setActionBusy(true);
    setActionError('');
    try {
      if (action === 'disable') {
        await disableTwoFactor(actionCode.trim());
        window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
        showSuccess(t('settings.twoFactor.disableSuccess'));
      } else {
        const result = await regenerateRecoveryCodes(actionCode.trim());
        setRecoveryCodes(result.recovery_codes);
        setCopied(false);
        showSuccess(t('settings.twoFactor.regenerateSuccess'));
      }
      setAction(null);
      setActionCode('');
    } catch (err) {
      setActionError(getErrorMessageOr(err, t('settings.twoFactor.invalidCode')));
    } finally {
      setActionBusy(false);
    }
  };

  // Regenerate is offered whenever ANY second factor is enrolled. With a
  // passkey on the account the proof dialog lets the user pick a code or a
  // passkey; a TOTP-only account keeps the plain code prompt.
  const startRegenerate = () => {
    if (hasPasskey) {
      setRegenError('');
      setRegenOpen(true);
      return;
    }
    openAction('regenerate');
  };

  const submitRegenerate = async (getProof: () => Promise<SecondFactorProof>) => {
    setRegenBusy(true);
    setRegenError('');
    try {
      const result = await regenerateRecoveryCodes(await getProof());
      setRecoveryCodes(result.recovery_codes);
      setCopied(false);
      setRegenOpen(false);
      showSuccess(t('settings.twoFactor.regenerateSuccess'));
    } catch (err) {
      setRegenError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : t('settings.passkeys.invalidProof'),
      );
    } finally {
      setRegenBusy(false);
    }
  };

  const closeRecoveryDialog = () => {
    setRecoveryCodes(null);
    setCopied(false);
  };

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
          <VerifiedUserIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('settings.twoFactor.title')}
          </Typography>
        </Box>
        <Divider sx={{ mb: 1.5 }} />

        {statusState === 'loading' ? (
          <CircularProgress size={24} />
        ) : statusState === 'error' ? (
          <LoadError
            message={t('settings.twoFactor.loadError')}
            onRetry={() => void refreshStatus()}
          />
        ) : !enabled ? (
          <Stack spacing={1}>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('settings.twoFactor.description')}
            </Typography>
            <Box>
              <Button variant="contained" size="small" onClick={startSetup} disabled={enrolling}>
                {enrolling
                  ? t('settings.twoFactor.settingUp')
                  : t('settings.twoFactor.enableButton')}
              </Button>
            </Box>
            {hasPasskey && (
              <Box>
                <Button size="small" variant="outlined" onClick={startRegenerate}>
                  {t('settings.twoFactor.regenerateButton')}
                </Button>
              </Box>
            )}
            {/* Only shown when the setup dialog is closed — while it is open the
                same error renders inside the dialog. */}
            {setupError && !setupOpen && (
              <Alert severity="error" sx={{ py: 0 }}>
                {setupError}
              </Alert>
            )}
          </Stack>
        ) : (
          <Stack spacing={1}>
            <Alert severity="success" sx={{ py: 0 }}>
              {t('settings.twoFactor.enabledBadge')}
            </Alert>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('settings.twoFactor.enabledDescription')}
            </Typography>
            <Stack direction="row" spacing={1}>
              <Button size="small" variant="outlined" onClick={startRegenerate}>
                {t('settings.twoFactor.regenerateButton')}
              </Button>
              <Button
                size="small"
                variant="outlined"
                color="error"
                onClick={() => openAction('disable')}
              >
                {t('settings.twoFactor.disableButton')}
              </Button>
            </Stack>
          </Stack>
        )}
      </CardContent>

      {/* Live proof before adding TOTP to a passkey-protected account */}
      <SecondFactorProofDialog
        open={proofOpen}
        busy={proofBusy}
        error={proofError}
        canUsePasskey={hasPasskey && isWebAuthnSupported()}
        onSubmitCode={(code) => void submitProof(async () => ({ code }))}
        onUsePasskey={() => void submitProof(proveWithAnyPasskey)}
        onClose={() => setProofOpen(false)}
      />

      {/* Live proof (code or passkey) before regenerating recovery codes */}
      <SecondFactorProofDialog
        open={regenOpen}
        busy={regenBusy}
        error={regenError}
        canUsePasskey={hasPasskey && isWebAuthnSupported()}
        title={t('settings.twoFactor.regenerate.title')}
        description={t('settings.twoFactor.regenerate.proofDescription')}
        onSubmitCode={(code) => void submitRegenerate(async () => ({ code }))}
        onUsePasskey={() => void submitRegenerate(proveWithAnyPasskey)}
        onClose={() => setRegenOpen(false)}
      />

      {/* Enrollment wizard: QR + manual key + confirm code */}
      <AppDialog
        open={setupOpen}
        onClose={() => !enrolling && setSetupOpen(false)}
        maxWidth="sm"
        fullWidth
      >
        <DialogTitle>{t('settings.twoFactor.setup.title')}</DialogTitle>
        <DialogContent>
          <Stack spacing={2}>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('settings.twoFactor.setup.description')}
            </Typography>
            {setupUrl && (
              <Box sx={{ display: 'flex', justifyContent: 'center', py: 1 }}>
                <QRCodeSVG value={setupUrl} size={180} />
              </Box>
            )}
            <Alert severity="warning" sx={{ py: 0 }}>
              {t('settings.twoFactor.setup.davWarning')}
            </Alert>
            <TextField
              label={t('settings.twoFactor.setup.manualKey')}
              value={setupSecret}
              size="small"
              fullWidth
              slotProps={{
                input: { readOnly: true },
                htmlInput: { style: { fontFamily: 'monospace' } },
              }}
            />
            <form onSubmit={(p0) => void handleConfirm(p0)}>
              <Stack spacing={1.5}>
                <TextField
                  label={t('settings.twoFactor.setup.codeLabel')}
                  type="text"
                  inputMode="numeric"
                  value={confirmCode}
                  onChange={(e) => setConfirmCode(e.target.value)}
                  required
                  fullWidth
                  size="small"
                  autoFocus
                  helperText={t('settings.twoFactor.setup.codeHelp')}
                />
                {setupError && (
                  <Alert severity="error" sx={{ py: 0 }}>
                    {setupError}
                  </Alert>
                )}
                <Button
                  type="submit"
                  variant="contained"
                  disabled={enrolling || confirmCode.trim().length === 0}
                >
                  {enrolling
                    ? t('settings.twoFactor.setup.enabling')
                    : t('settings.twoFactor.setup.confirmButton')}
                </Button>
              </Stack>
            </form>
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setSetupOpen(false)} disabled={enrolling}>
            {t('common.cancel')}
          </Button>
        </DialogActions>
      </AppDialog>

      {/* Code prompt for disable / regenerate */}
      <AppDialog
        open={action !== null}
        onClose={() => !actionBusy && setAction(null)}
        maxWidth="xs"
        fullWidth
      >
        <DialogTitle>
          {action === 'disable'
            ? t('settings.twoFactor.disable.title')
            : t('settings.twoFactor.regenerate.title')}
        </DialogTitle>
        <DialogContent>
          <form onSubmit={(p0) => void submitAction(p0)}>
            <Stack spacing={1.5}>
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {action === 'disable'
                  ? t('settings.twoFactor.disable.description')
                  : t('settings.twoFactor.regenerate.description')}
              </Typography>
              <TextField
                label={t('settings.twoFactor.codePromptLabel')}
                type="text"
                value={actionCode}
                onChange={(e) => setActionCode(e.target.value)}
                required
                fullWidth
                size="small"
                autoFocus
              />
              {actionError && (
                <Alert severity="error" sx={{ py: 0 }}>
                  {actionError}
                </Alert>
              )}
              <Button
                type="submit"
                variant="contained"
                color={action === 'disable' ? 'error' : 'primary'}
                disabled={actionBusy}
              >
                {actionBusy ? t('settings.twoFactor.submitting') : t('settings.twoFactor.confirm')}
              </Button>
            </Stack>
          </form>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setAction(null)} disabled={actionBusy}>
            {t('common.cancel')}
          </Button>
        </DialogActions>
      </AppDialog>

      {/* Recovery codes — shown exactly once */}
      <Dialog open={recoveryCodes !== null} onClose={closeRecoveryDialog} maxWidth="sm" fullWidth>
        <DialogTitle>{t('settings.twoFactor.recovery.title')}</DialogTitle>
        <DialogContent>
          <Alert severity="warning" sx={{ mb: 2 }}>
            {t('settings.twoFactor.recovery.warning')}
          </Alert>
          <Typography
            variant="body2"
            sx={{
              color: 'text.secondary',
              mb: 1,
            }}
          >
            {t('settings.twoFactor.recovery.description')}
          </Typography>
          <Surface
            variant="inset"
            sx={{
              fontFamily: 'monospace',
              fontSize: '0.9rem',
              p: 1.5,
              display: 'grid',
              gridTemplateColumns: '1fr 1fr',
              gap: 0.5,
            }}
          >
            {recoveryCodes?.map((code) => (
              <Typography key={code} variant="body2" sx={{ fontFamily: 'monospace' }}>
                {code}
              </Typography>
            ))}
          </Surface>
          <Box sx={{ mt: 1 }}>
            <Button
              size="small"
              startIcon={<ContentCopyIcon />}
              onClick={() => void handleCopyCodes()}
            >
              {copied
                ? t('settings.twoFactor.recovery.copied')
                : t('settings.twoFactor.recovery.copy')}
            </Button>
          </Box>
        </DialogContent>
        <DialogActions>
          <Button variant="contained" onClick={closeRecoveryDialog}>
            {t('settings.twoFactor.recovery.done')}
          </Button>
        </DialogActions>
      </Dialog>
    </Card>
  );
}
