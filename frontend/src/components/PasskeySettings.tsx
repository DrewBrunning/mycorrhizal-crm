import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import KeyIcon from '@mui/icons-material/Key';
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
  List,
  ListItem,
  ListItemText,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type Passkey,
  type PasskeyEnrollmentProof,
  proveWithAnyPasskey,
  proveWithOtherPasskey,
  renamePasskey,
  type SecondFactorProof,
} from '../api/webauthn';
import { useSnackbar } from '../context/SnackbarContext';
import { useSecondFactorStatus } from '../hooks/useSecondFactorStatus';
import { useWebAuthn } from '../hooks/useWebAuthn';
import { formatLocalDate } from '../timeFormat';
import { copyToClipboard } from '../utils/clipboard';
import { getErrorMessage, isMissingFieldError } from '../utils/errorHandler';
import { isCeremonyCancelled, isWebAuthnSupported } from '../webauthnCeremony';
import AppDialog from './AppDialog';
import LoadError from './LoadError';
import SecondFactorProofDialog from './SecondFactorProofDialog';
import Surface from './Surface';

// PasskeySettings is the settings-page card for passkeys (issue #594, the
// frontend half of #593): enroll via the browser's WebAuthn API, list, and
// remove. Removal needs a live second-factor proof (ASVS 3.7.1), so it reuses
// TwoFactorSettings' code-prompt dialog shape — with an extra "use another
// passkey" route for accounts that have no authenticator app. Adding a passkey
// re-authenticates: the account password always, plus the same live proof
// (issue #1337) once the account already holds a second factor. The server
// enforces both; the one-time post-login offer (PasskeyEnrollmentOffer) is the
// only enrolment that skips them.
export default function PasskeySettings() {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();
  const { passkeys, loading, error: loadError, register, remove, refresh } = useWebAuthn();
  const { state: secondFactorState, totpEnabled, hasPasskey } = useSecondFactorStatus();
  const supported = isWebAuthnSupported();

  const [name, setName] = useState('');
  const [adding, setAdding] = useState(false);
  const [recoveryCodes, setRecoveryCodes] = useState<string[] | null>(null);
  const [copied, setCopied] = useState(false);

  // Enrollment proof (issue #1337): required once the account already holds a
  // second factor — a passkey, or a confirmed authenticator app. If the status
  // read fails, or the server reports a missing code, keep the field available
  // and let the server decide (issues #4121).
  const [serverNeedsCode, setServerNeedsCode] = useState(false);
  const [proofOpen, setProofOpen] = useState(false);
  const [proofBusy, setProofBusy] = useState(false);
  const [proofError, setProofError] = useState('');

  // Removal proof dialog: `removing` is the passkey being removed.
  const [removing, setRemoving] = useState<Passkey | null>(null);
  const [proofCode, setProofCode] = useState('');
  const [busy, setBusy] = useState(false);
  const [removeError, setRemoveError] = useState('');

  // Rename dialog (issue #1793): a label is display-only, so no proof.
  const [renaming, setRenaming] = useState<Passkey | null>(null);
  const [renameName, setRenameName] = useState('');
  const [renameBusy, setRenameBusy] = useState(false);
  const [renameError, setRenameError] = useState('');

  const formatDate = (iso?: string | null) => (iso ? formatLocalDate(iso) : '');

  // runAdd is the enrollment itself; failures propagate so the caller decides
  // where the message lands (the page alert, or the proof dialog).
  const runAdd = async (proof: PasskeyEnrollmentProof) => {
    setAdding(true);
    try {
      const result = await register(name, proof);
      setName('');
      if (result.recovery_codes.length > 0) {
        setRecoveryCodes(result.recovery_codes);
        setCopied(false);
      }
      window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
      showSuccess(t('settings.passkeys.addSuccess'));
    } finally {
      setAdding(false);
    }
  };

  const needsProof = passkeys.length > 0 || totpEnabled;
  const statusUnknown = secondFactorState === 'error';
  const codeVisible =
    serverNeedsCode ||
    statusUnknown ||
    (secondFactorState === 'ready' && (totpEnabled || hasPasskey));
  const codeOptional = statusUnknown && !serverNeedsCode;

  const startAdd = () => {
    setServerNeedsCode(false);
    setProofError('');
    setProofOpen(true);
  };

  // Enrolls after re-authentication. The dialog stays open with the failure
  // (wrong password or code, cancelled prompt, browser refusal) until fixed or
  // cancelled. A first passkey sends the password alone.
  const submitProof = async (
    password: string,
    getProof: () => Promise<Partial<SecondFactorProof>>,
  ) => {
    setProofBusy(true);
    setProofError('');
    try {
      await runAdd({ current_password: password, ...(await getProof()) });
      setProofOpen(false);
    } catch (err) {
      if (isMissingFieldError(err, 'code')) setServerNeedsCode(true);
      setProofError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : needsProof
              ? t('settings.passkeys.invalidProof')
              : t('settings.passkeys.addError'),
      );
    } finally {
      setProofBusy(false);
    }
  };

  const openRemove = (passkey: Passkey) => {
    setRemoving(passkey);
    setProofCode('');
    setRemoveError('');
  };

  const openRename = (passkey: Passkey) => {
    setRenaming(passkey);
    setRenameName(passkey.name);
    setRenameError('');
  };

  const submitRename = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!renaming) return;
    setRenameBusy(true);
    setRenameError('');
    try {
      await renamePasskey(renaming.id, renameName.trim());
      setRenaming(null);
      await refresh();
      showSuccess(t('settings.passkeys.renameSuccess'));
    } catch (err) {
      setRenameError(
        err instanceof Error && err.message
          ? getErrorMessage(err)
          : t('settings.passkeys.renameError'),
      );
    } finally {
      setRenameBusy(false);
    }
  };

  const finishRemove = async (proof: Parameters<typeof remove>[1]) => {
    if (!removing) return;
    setBusy(true);
    setRemoveError('');
    try {
      await remove(removing.id, proof);
      setRemoving(null);
      setProofCode('');
      window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
      showSuccess(t('settings.passkeys.removeSuccess'));
    } catch (err) {
      setRemoveError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : t('settings.passkeys.invalidProof'),
      );
    } finally {
      setBusy(false);
    }
  };

  const submitRemove = (e: React.FormEvent) => {
    e.preventDefault();
    void finishRemove({ code: proofCode.trim() });
  };

  const removeWithPasskey = async () => {
    if (!removing) return;
    setBusy(true);
    setRemoveError('');
    try {
      await finishRemove(await proveWithOtherPasskey(removing.id));
    } catch (err) {
      setRemoveError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : t('settings.passkeys.invalidProof'),
      );
      setBusy(false);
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

  const closeRecoveryDialog = () => {
    setRecoveryCodes(null);
    setCopied(false);
  };

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
          <KeyIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('settings.passkeys.title')}
          </Typography>
        </Box>
        <Divider sx={{ mb: 1.5 }} />

        {loading ? (
          <CircularProgress size={24} />
        ) : (
          <Stack spacing={1}>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t('settings.passkeys.description')}
            </Typography>
            <Alert severity="info" role="status" sx={{ py: 0 }}>
              {t('settings.passkeys.davWarning')}
            </Alert>

            {loadError && <LoadError message={loadError} onRetry={() => void refresh()} />}

            {passkeys.length === 0 && loadError ? null : passkeys.length === 0 ? (
              <Typography variant="body2">{t('settings.passkeys.empty')}</Typography>
            ) : (
              <List dense disablePadding aria-label={t('settings.passkeys.listLabel')}>
                {passkeys.map((p) => (
                  <ListItem
                    key={p.id}
                    disableGutters
                    secondaryAction={
                      <Box sx={{ display: 'flex', gap: 0.5 }}>
                        <Button
                          size="small"
                          onClick={() => openRename(p)}
                          aria-label={t('settings.passkeys.renameAria', { name: p.name })}
                        >
                          {t('settings.passkeys.renameButton')}
                        </Button>
                        <Button
                          size="small"
                          color="error"
                          onClick={() => openRemove(p)}
                          aria-label={t('settings.passkeys.removeAria', { name: p.name })}
                        >
                          {t('settings.passkeys.removeButton')}
                        </Button>
                      </Box>
                    }
                  >
                    <ListItemText
                      primary={p.name}
                      secondary={
                        p.last_used_at
                          ? t('settings.passkeys.createdLastUsed', {
                              created: formatDate(p.created_at),
                              lastUsed: formatDate(p.last_used_at),
                            })
                          : t('settings.passkeys.createdNeverUsed', {
                              created: formatDate(p.created_at),
                            })
                      }
                    />
                  </ListItem>
                ))}
              </List>
            )}

            {!supported ? (
              <Alert severity="info" role="status" sx={{ py: 0 }}>
                {t('settings.passkeys.unsupported')}
              </Alert>
            ) : (
              <Stack direction="row" spacing={1} sx={{ alignItems: 'flex-start' }}>
                <TextField
                  label={t('settings.passkeys.nameLabel')}
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  size="small"
                  disabled={adding}
                  slotProps={{ htmlInput: { maxLength: 100 } }}
                  helperText={t('settings.passkeys.nameHelp')}
                />
                <Button
                  variant="contained"
                  size="small"
                  sx={{ mt: 0.5 }}
                  onClick={startAdd}
                  disabled={adding}
                >
                  {adding ? t('settings.passkeys.adding') : t('settings.passkeys.addButton')}
                </Button>
              </Stack>
            )}
          </Stack>
        )}
      </CardContent>

      {/* Live second-factor proof for adding a further factor (issue #1337) */}
      <SecondFactorProofDialog
        open={proofOpen}
        busy={proofBusy}
        error={proofError}
        canUsePasskey={passkeys.length > 0 && supported}
        requirePassword
        requireCode={codeVisible}
        codeOptional={codeOptional}
        title={t('settings.passkeys.reauth.title')}
        description={
          codeVisible
            ? t('settings.passkeys.reauth.descriptionWithFactor')
            : t('settings.passkeys.reauth.description')
        }
        onSubmitCode={(code, password) =>
          void submitProof(password, async () => (codeVisible && code.length > 0 ? { code } : {}))
        }
        onUsePasskey={(password) => void submitProof(password, proveWithAnyPasskey)}
        onClose={() => setProofOpen(false)}
      />

      <AppDialog
        open={renaming !== null}
        onClose={() => !renameBusy && setRenaming(null)}
        maxWidth="xs"
        fullWidth
      >
        <DialogTitle>{t('settings.passkeys.rename.title')}</DialogTitle>
        <DialogContent>
          <form onSubmit={(event) => void submitRename(event)}>
            <Stack spacing={1.5} sx={{ mt: 1 }}>
              <TextField
                label={t('settings.passkeys.rename.label')}
                value={renameName}
                onChange={(event) => setRenameName(event.target.value)}
                required
                fullWidth
                size="small"
                autoFocus
                slotProps={{ htmlInput: { maxLength: 100 } }}
              />
              {renameError && (
                <Alert severity="error" sx={{ py: 0 }}>
                  {renameError}
                </Alert>
              )}
              <Button
                type="submit"
                variant="contained"
                disabled={renameBusy || renameName.trim().length === 0}
              >
                {renameBusy ? t('common.saving') : t('common.save')}
              </Button>
            </Stack>
          </form>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setRenaming(null)} disabled={renameBusy}>
            {t('common.cancel')}
          </Button>
        </DialogActions>
      </AppDialog>

      {/* Live second-factor proof for removal */}
      <AppDialog
        open={removing !== null}
        onClose={() => !busy && setRemoving(null)}
        maxWidth="xs"
        fullWidth
      >
        <DialogTitle>{t('settings.passkeys.remove.title')}</DialogTitle>
        <DialogContent>
          <form onSubmit={submitRemove}>
            <Stack spacing={1.5}>
              <Typography variant="body2" sx={{ color: 'text.secondary' }}>
                {t('settings.passkeys.remove.description', { name: removing?.name ?? '' })}
              </Typography>
              <TextField
                label={t('settings.passkeys.remove.codeLabel')}
                type="text"
                value={proofCode}
                onChange={(e) => setProofCode(e.target.value)}
                required
                fullWidth
                size="small"
                autoFocus
              />
              {removeError && (
                <Alert severity="error" sx={{ py: 0 }}>
                  {removeError}
                </Alert>
              )}
              <Button
                type="submit"
                variant="contained"
                color="error"
                disabled={busy || proofCode.trim().length === 0}
              >
                {busy
                  ? t('settings.passkeys.remove.submitting')
                  : t('settings.passkeys.remove.confirm')}
              </Button>
              {passkeys.length > 1 && supported && (
                <Button variant="outlined" onClick={() => void removeWithPasskey()} disabled={busy}>
                  {t('settings.passkeys.remove.useAnotherPasskey')}
                </Button>
              )}
            </Stack>
          </form>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setRemoving(null)} disabled={busy}>
            {t('common.cancel')}
          </Button>
        </DialogActions>
      </AppDialog>

      {/* Recovery codes — minted with the account's first second factor,
          shown exactly once. Reuses the TOTP wizard's copy. */}
      <Dialog open={recoveryCodes !== null} onClose={closeRecoveryDialog} maxWidth="sm" fullWidth>
        <DialogTitle>{t('settings.twoFactor.recovery.title')}</DialogTitle>
        <DialogContent>
          <Alert severity="warning" sx={{ mb: 2 }}>
            {t('settings.twoFactor.recovery.warning')}
          </Alert>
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
