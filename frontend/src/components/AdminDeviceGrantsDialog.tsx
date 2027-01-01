import {
  Alert,
  Box,
  Button,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  adminRevokeAllDeviceGrants,
  adminRevokeDeviceGrant,
  getAdminDeviceGrants,
} from '../api/admin';
import type { DeviceGrant } from '../api/deviceGrants';
import { useSnackbar } from '../context/SnackbarContext';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';
import AppDialog from './AppDialog';

interface AdminDeviceGrantsDialogProps {
  /** Null closes the dialog; otherwise the target account to manage. */
  userId: number | null;
  username: string;
  onClose: () => void;
}

// AdminDeviceGrantsDialog is the operator-side lost/stolen-device response for
// issue #3301: list a target user's standing biometric-login grants and revoke
// one or all of them. A revoked grant's next exchange fails closed, so the
// device must sign in with a password again.
export default function AdminDeviceGrantsDialog({
  userId,
  username,
  onClose,
}: AdminDeviceGrantsDialogProps) {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();
  const [grants, setGrants] = useState<DeviceGrant[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [busyId, setBusyId] = useState<number | null>(null);
  const [revokingAll, setRevokingAll] = useState(false);

  const refocus = useRefocusAfterFailure(busyId !== null || revokingAll);

  useEffect(() => {
    if (userId === null) return;
    let cancelled = false;
    setLoading(true);
    setError('');
    setGrants(null);
    getAdminDeviceGrants(userId)
      .then((response) => {
        if (!cancelled) setGrants(response.device_grants);
      })
      .catch((err) => {
        if (!cancelled) setError(getErrorMessageOr(err, t('users.deviceGrants.loadError')));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [userId, t]);

  if (userId === null) return null;

  const refresh = async () => {
    const response = await getAdminDeviceGrants(userId);
    setGrants(response.device_grants);
  };

  const handleRevoke = async (grant: DeviceGrant) => {
    if (grant.id === undefined) return;
    setBusyId(grant.id);
    try {
      await adminRevokeDeviceGrant(userId, grant.id);
      showSuccess(t('users.deviceGrants.revokeSuccess'));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('users.deviceGrants.revokeError')));
    } finally {
      setBusyId(null);
    }
  };

  const handleRevokeAll = async () => {
    setRevokingAll(true);
    try {
      const result = await adminRevokeAllDeviceGrants(userId);
      showSuccess(t('users.deviceGrants.revokeAllSuccess', { count: result.revoked }));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('users.deviceGrants.revokeAllError')));
    } finally {
      setRevokingAll(false);
    }
  };

  const formatWhen = (iso?: string | null) =>
    iso ? formatLocalDateTime(new Date(iso)) : t('users.deviceGrants.neverUsed');
  const deviceLabel = (grant: DeviceGrant) => grant.label || t('users.deviceGrants.unnamed');

  return (
    <AppDialog open onClose={onClose} maxWidth="md" fullWidth>
      <DialogTitle>{t('users.deviceGrants.title', { username })}</DialogTitle>
      <DialogContent>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
          {t('users.deviceGrants.description')}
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
              <Table size="small" aria-label={t('users.deviceGrants.title', { username })}>
                <TableHead>
                  <TableRow>
                    <TableCell>{t('users.deviceGrants.device')}</TableCell>
                    <TableCell>{t('users.deviceGrants.created')}</TableCell>
                    <TableCell>{t('users.deviceGrants.lastUsed')}</TableCell>
                    <TableCell align="right">{t('users.deviceGrants.actions')}</TableCell>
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
                          size="small"
                          color="error"
                          disabled={busyId === grant.id || revokingAll}
                          aria-label={t('users.deviceGrants.revokeNamed', {
                            device: deviceLabel(grant),
                          })}
                          onClick={(e) => {
                            refocus(e.currentTarget);
                            void handleRevoke(grant);
                          }}
                        >
                          {t('users.deviceGrants.revoke')}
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
                onClick={(e) => {
                  refocus(e.currentTarget);
                  void handleRevokeAll();
                }}
              >
                {t('users.deviceGrants.revokeAllButton')}
              </Button>
            </Box>
          </>
        ) : (
          <Typography variant="body2" color="text.secondary">
            {t('users.deviceGrants.empty')}
          </Typography>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>{t('users.deviceGrants.close')}</Button>
      </DialogActions>
    </AppDialog>
  );
}
