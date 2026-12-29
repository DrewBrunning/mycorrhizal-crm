import {
  Alert,
  Card,
  CardContent,
  CircularProgress,
  FormControlLabel,
  Switch,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getCurrentUser } from '../api/admin';
import { getTwoFactorStatus, updateDAVPasswordPolicy } from '../api/users';
import { listPasskeys } from '../api/webauthn';
import { useSnackbar } from '../context/SnackbarContext';
import { useServerCapabilities } from '../hooks/useServerCapabilities';
import { getErrorMessageOr } from '../utils/errorHandler';

// Issue #2010: the account password is accepted on CardDAV/CalDAV only when
// the user opts in and has no second factor enrolled. This card makes that
// policy visible and adjustable.
//
// Issue #4390: not shown when the server serves neither CardDAV nor CalDAV.
// An unreachable /health keeps the card.
export default function DAVPasswordSettings() {
  const { status, has } = useServerCapabilities();
  if (status === 'loading') return null;
  if (status === 'ready' && !has('carddav') && !has('caldav')) return null;
  return <DAVPasswordCard />;
}

function DAVPasswordCard() {
  const { t } = useTranslation();
  const { showSuccess } = useSnackbar();
  const [allow, setAllow] = useState(false);
  const [hasSecondFactor, setHasSecondFactor] = useState(false);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  // False until a read succeeds, and again after a failed save or read: the
  // switch stays locked while the server's value is unknown (#4024).
  const [known, setKnown] = useState(false);
  const [error, setError] = useState('');
  const latestRead = useRef(0);
  const reading = useRef(false);
  const savingRef = useRef(false);
  // A read wanted during a save, or overtaken by one, runs once the save answers.
  const reloadAfterSave = useRef(false);

  // keepError leaves the failed save's error on screen.
  const load = useCallback(
    async (keepError = false) => {
      const id = ++latestRead.current;
      reading.current = true;
      if (!keepError) setError('');
      try {
        const [user, status, passkeys] = await Promise.all([
          getCurrentUser(),
          getTwoFactorStatus(),
          listPasskeys(),
        ]);
        if (id !== latestRead.current) return;
        setAllow(!!user.allow_dav_password);
        setHasSecondFactor(!!status.enabled || passkeys.length > 0);
        setKnown(true);
      } catch {
        if (id !== latestRead.current) return;
        setKnown(false);
        if (!keepError) setError(t('davPassword.loadError'));
      }
      reading.current = false;
      setLoading(false);
    },
    [t],
  );

  useEffect(() => {
    void load();
    const onSecondFactorChanged = () => {
      if (savingRef.current) reloadAfterSave.current = true;
      else void load();
    };
    window.addEventListener('mycorrhizal:second-factor-changed', onSecondFactorChanged);
    return () =>
      window.removeEventListener('mycorrhizal:second-factor-changed', onSecondFactorChanged);
  }, [load]);

  const handleToggle = async (checked: boolean) => {
    savingRef.current = true;
    reloadAfterSave.current = reading.current;
    latestRead.current += 1;
    reading.current = false;
    setSaving(true);
    setError('');
    let failed = false;
    try {
      const next = await updateDAVPasswordPolicy(checked);
      setAllow(next);
      showSuccess(t('davPassword.success'));
    } catch (err) {
      // A failure does not say whether the server stored the value (a lost
      // response, a second factor added elsewhere), so read everything again.
      failed = true;
      reloadAfterSave.current = true;
      setKnown(false);
      setError(getErrorMessageOr(err, t('davPassword.error')));
    }
    while (reloadAfterSave.current) {
      reloadAfterSave.current = false;
      await load(failed);
    }
    savingRef.current = false;
    setSaving(false);
  };

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500, mb: 1 }}>
          {t('davPassword.title')}
        </Typography>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 1.5 }}>
          {t('davPassword.description')}
        </Typography>
        {loading ? (
          <CircularProgress size={24} />
        ) : (
          <>
            {error && (
              <Alert severity="error" sx={{ mb: 1.5 }}>
                {error}
              </Alert>
            )}
            {hasSecondFactor && (
              <Alert severity="info" role="status" sx={{ mb: 1.5 }}>
                {t('davPassword.twoFactorNotice')}
              </Alert>
            )}
            <FormControlLabel
              control={
                <Switch
                  checked={allow && !hasSecondFactor}
                  disabled={!known || saving || hasSecondFactor}
                  onChange={(event) => void handleToggle(event.target.checked)}
                />
              }
              label={t('davPassword.toggle')}
            />
          </>
        )}
      </CardContent>
    </Card>
  );
}
