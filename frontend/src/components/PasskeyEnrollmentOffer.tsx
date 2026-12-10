import {
  Alert,
  Box,
  Button,
  DialogActions,
  DialogContent,
  DialogTitle,
  Stack,
  Typography,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { listPasskeys, registerPasskey } from '../api/webauthn';
import {
  consumePasskeyOffer,
  dismissPasskeyOfferForGood,
  isPasskeyOfferDismissed,
} from '../passkeyOffer';
import { getErrorMessage } from '../utils/errorHandler';
import { isCeremonyCancelled, isWebAuthnSupported } from '../webauthnCeremony';
import AppDialog from './AppDialog';

// PasskeyEnrollmentOffer is the one-time "Sign in faster with a passkey?"
// prompt shown right after a password (or password + code) sign-in
// (LoginPage queues it via requestPasskeyOffer). It enrolls through the
// server's single-use post-login window, so it asks for nothing: the user has
// just proved every factor the account has. It is offered only when the
// browser supports WebAuthn, the account has no passkey yet and the user has
// not chosen "Don't ask again". Settings → Passkeys stays the place to add or
// remove passkeys at any other time (with re-authentication).
export default function PasskeyEnrollmentOffer() {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [recoveryCodes, setRecoveryCodes] = useState<string[] | null>(null);

  useEffect(() => {
    // Consumed on mount whatever happens next: the offer appears at most once
    // per sign-in.
    if (!consumePasskeyOffer() || !isWebAuthnSupported() || isPasskeyOfferDismissed()) return;
    let cancelled = false;
    listPasskeys()
      .then((passkeys) => {
        if (!cancelled && passkeys.length === 0) setOpen(true);
      })
      .catch(() => {
        // Non-critical: no offer this time; Settings still works.
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const close = () => {
    setOpen(false);
    setRecoveryCodes(null);
  };

  const add = async () => {
    setBusy(true);
    setError('');
    try {
      const result = await registerPasskey();
      window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
      if (result.recovery_codes.length > 0) {
        setRecoveryCodes(result.recovery_codes);
      } else {
        close();
      }
    } catch (err) {
      setError(
        isCeremonyCancelled(err)
          ? t('settings.passkeys.cancelled')
          : err instanceof Error && err.message
            ? getErrorMessage(err)
            : t('settings.passkeys.addError'),
      );
    } finally {
      setBusy(false);
    }
  };

  const neverAsk = () => {
    dismissPasskeyOfferForGood();
    close();
  };

  return (
    <AppDialog open={open} onClose={() => !busy && close()} maxWidth="xs" fullWidth>
      <DialogTitle>{t('passkeyOffer.title')}</DialogTitle>
      <DialogContent>
        {recoveryCodes ? (
          <Stack spacing={1.5}>
            <Typography variant="body2">{t('passkeyOffer.recoveryCodes')}</Typography>
            <Box component="ul" sx={{ m: 0, pl: 2, fontFamily: 'monospace' }}>
              {recoveryCodes.map((code) => (
                <li key={code}>{code}</li>
              ))}
            </Box>
          </Stack>
        ) : (
          <Stack spacing={1.5}>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t('passkeyOffer.description')}
            </Typography>
            {error && (
              <Alert severity="error" sx={{ py: 0 }}>
                {error}
              </Alert>
            )}
            <Button variant="text" onClick={neverAsk} disabled={busy}>
              {t('passkeyOffer.never')}
            </Button>
          </Stack>
        )}
      </DialogContent>
      <DialogActions>
        {recoveryCodes ? (
          <Button variant="contained" onClick={close}>
            {t('passkeyOffer.done')}
          </Button>
        ) : (
          <>
            <Button onClick={close} disabled={busy}>
              {t('passkeyOffer.notNow')}
            </Button>
            <Button variant="contained" onClick={() => void add()} disabled={busy}>
              {busy ? t('settings.passkeys.adding') : t('passkeyOffer.add')}
            </Button>
          </>
        )}
      </DialogActions>
    </AppDialog>
  );
}
