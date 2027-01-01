import FingerprintIcon from '@mui/icons-material/Fingerprint';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  CircularProgress,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type DeviceGrant,
  getDeviceGrants,
  revokeAllDeviceGrants,
  revokeDeviceGrant,
} from '../api/deviceGrants';
import { useSnackbar } from '../context/SnackbarContext';
import { useFocusAfterRemoval } from '../hooks/useFocusAfterRemoval';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';

// DeviceGrantsSettings is the settings-page card for issue #3301: the devices
// enrolled for biometric sign-in (issue #722), each revocable, plus a
// "revoke every device" action. Revoking removes the server grant; the
// device's next grant exchange fails closed and it must sign in with a
// password again.
export default function DeviceGrantsSettings() {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();

  const [grants, setGrants] = useState<DeviceGrant[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [busyId, setBusyId] = useState<number | null>(null);
  const [revokingAll, setRevokingAll] = useState(false);

  // A revoke that succeeds but cannot refetch swaps the table for the error,
  // which removes the focused button just as a removed row does (#4453).
  const headingRef = useRef<HTMLHeadingElement>(null);
  const revokeFocus = useFocusAfterRemoval(headingRef, error || grants);

  const refocusFailed = useRefocusAfterFailure(busyId !== null || revokingAll);

  const refresh = async () => {
    try {
      const response = await getDeviceGrants();
      setGrants(response.device_grants);
      setError('');
    } catch (err) {
      setError(getErrorMessageOr(err, t('deviceGrants.loadError')));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const handleRevoke = async (grant: DeviceGrant, button: HTMLElement) => {
    if (grant.id === undefined) return;
    setBusyId(grant.id);
    try {
      await revokeDeviceGrant(grant.id);
      revokeFocus.request(
        (grants ?? []).flatMap((g) => g.id ?? []),
        grant.id,
      );
      showSuccess(t('deviceGrants.revokeSuccess'));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('deviceGrants.revokeError')));
      refocusFailed(button);
    } finally {
      setBusyId(null);
    }
  };

  const handleRevokeAll = async (button: HTMLElement) => {
    setRevokingAll(true);
    try {
      const result = await revokeAllDeviceGrants();
      // Nothing is left to move to: straight to the heading.
      revokeFocus.request([], '');
      showSuccess(t('deviceGrants.revokeAllSuccess', { count: result.revoked }));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('deviceGrants.revokeAllError')));
      refocusFailed(button);
    } finally {
      setRevokingAll(false);
    }
  };

  const formatWhen = (iso?: string | null) =>
    iso ? formatLocalDateTime(new Date(iso)) : t('deviceGrants.neverUsed');
  const deviceLabel = (grant: DeviceGrant) => grant.label || t('deviceGrants.unnamed');

  return (
    <Card sx={{ mt: 3 }}>
      <CardContent>
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
          <FingerprintIcon color="action" />
          <Typography
            ref={headingRef}
            tabIndex={-1}
            variant="subtitle1"
            component="h2"
            sx={{ fontWeight: 500 }}
          >
            {t('deviceGrants.title')}
          </Typography>
        </Box>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
          {t('deviceGrants.description')}
        </Typography>

        {loading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 3 }}>
            <CircularProgress size={24} />
          </Box>
        ) : error ? (
          <Alert severity="error">{error}</Alert>
        ) : grants && grants.length > 0 ? (
          <>
            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small" aria-label={t('deviceGrants.title')}>
                <TableHead>
                  <TableRow>
                    <TableCell>{t('deviceGrants.device')}</TableCell>
                    <TableCell>{t('deviceGrants.created')}</TableCell>
                    <TableCell>{t('deviceGrants.lastUsed')}</TableCell>
                    <TableCell align="right">{t('deviceGrants.actions')}</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {grants.map((grant, index) => (
                    <TableRow key={grant.id ?? index}>
                      <TableCell>{deviceLabel(grant)}</TableCell>
                      <TableCell>{formatWhen(grant.created_at)}</TableCell>
                      <TableCell>{formatWhen(grant.last_used_at)}</TableCell>
                      <TableCell align="right">
                        <Button
                          ref={grant.id === undefined ? undefined : revokeFocus.register(grant.id)}
                          size="small"
                          color="error"
                          disabled={busyId === grant.id || revokingAll}
                          aria-label={t('deviceGrants.revokeNamed', {
                            device: deviceLabel(grant),
                          })}
                          onClick={(e) => void handleRevoke(grant, e.currentTarget)}
                        >
                          {t('deviceGrants.revoke')}
                        </Button>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </Box>
            <Box sx={{ mt: 2 }}>
              <Button
                variant="outlined"
                color="error"
                disabled={revokingAll}
                onClick={(e) => void handleRevokeAll(e.currentTarget)}
              >
                {t('deviceGrants.revokeAllButton')}
              </Button>
            </Box>
          </>
        ) : (
          <Typography variant="body2" color="text.secondary">
            {t('deviceGrants.empty')}
          </Typography>
        )}
      </CardContent>
    </Card>
  );
}
