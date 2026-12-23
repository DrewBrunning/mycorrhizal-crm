import {
  Alert,
  Button,
  DialogActions,
  DialogContent,
  DialogTitle,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import AppDialog from './AppDialog';

interface SecondFactorProofDialogProps {
  open: boolean;
  busy: boolean;
  error: string;
  // Offer "verify with a passkey instead" (the account has one and the browser
  // supports the ceremony).
  canUsePasskey: boolean;
  // The second argument is the account password when requirePassword is set
  // (otherwise '').
  onSubmitCode: (code: string, password: string) => void;
  onUsePasskey: (password: string) => void;
  onClose: () => void;
  // Override the enrollment wording for another proof-gated action (issue #1354,
  // recovery-code regeneration).
  title?: string;
  description?: string;
  // Passwordless-enrolment re-authentication (adding a passkey from
  // Settings): ask for the account password too. requireCode=false drops the
  // code field for an account with no second factor yet, where the password
  // alone re-authenticates.
  requirePassword?: boolean;
  requireCode?: boolean;
}

// SecondFactorProofDialog asks for a live proof before an ADDITIONAL second
// factor is enrolled (issue #1337): a TOTP/recovery code, or an assertion from
// an existing passkey. Removal has the same bar and its own dialog
// (PasskeySettings' remove flow). Adding a passkey from Settings also asks for
// the account password (requirePassword), even for a first factor.
export default function SecondFactorProofDialog({
  open,
  busy,
  error,
  canUsePasskey,
  onSubmitCode,
  onUsePasskey,
  onClose,
  title,
  description,
  requirePassword = false,
  requireCode = true,
}: SecondFactorProofDialogProps) {
  const { t } = useTranslation();
  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');

  useEffect(() => {
    if (open) {
      setCode('');
      setPassword('');
    }
  }, [open]);

  const passwordMissing = requirePassword && password.length === 0;
  const codeMissing = requireCode && code.trim().length === 0;

  return (
    <AppDialog open={open} onClose={() => !busy && onClose()} maxWidth="xs" fullWidth>
      <DialogTitle>{title ?? t('settings.secondFactorProof.title')}</DialogTitle>
      <DialogContent>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            onSubmitCode(code.trim(), password);
          }}
        >
          <Stack spacing={1.5}>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {description ?? t('settings.secondFactorProof.description')}
            </Typography>
            {requirePassword && (
              <TextField
                label={t('settings.secondFactorProof.passwordLabel')}
                type="password"
                autoComplete="current-password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                required
                fullWidth
                size="small"
              />
            )}
            {requireCode && (
              <TextField
                label={t('settings.secondFactorProof.codeLabel')}
                type="text"
                autoComplete="one-time-code"
                value={code}
                onChange={(e) => setCode(e.target.value)}
                required
                fullWidth
                size="small"
                autoFocus={!requirePassword}
              />
            )}
            {error && (
              <Alert severity="error" sx={{ py: 0 }}>
                {error}
              </Alert>
            )}
            <Button
              type="submit"
              variant="contained"
              disabled={busy || passwordMissing || codeMissing}
            >
              {busy
                ? t('settings.secondFactorProof.submitting')
                : t('settings.secondFactorProof.confirm')}
            </Button>
            {canUsePasskey && requireCode && (
              <Button
                variant="outlined"
                onClick={() => onUsePasskey(password)}
                disabled={busy || passwordMissing}
              >
                {t('settings.secondFactorProof.usePasskey')}
              </Button>
            )}
          </Stack>
        </form>
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose} disabled={busy}>
          {t('common.cancel')}
        </Button>
      </DialogActions>
    </AppDialog>
  );
}
