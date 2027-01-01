import DevicesIcon from '@mui/icons-material/Devices';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  CircularProgress,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Tooltip,
  Typography,
} from '@mui/material';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getDeviceGrants } from '../api/deviceGrants';
import { getSessions, revokeOtherSessions, revokeSession, type Session } from '../api/sessions';
import { logoutAndRedirect } from '../auth';
import { useSnackbar } from '../context/SnackbarContext';
import { useFocusAfterRemoval } from '../hooks/useFocusAfterRemoval';
import { refocusAfterDialog, useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';
import { describeUserAgent } from '../utils/userAgent';
import ShareConfirmDialog from './ShareConfirmDialog';

// SessionsSettings is the settings-page card for issue #866 (ASVS 3.3.4): the
// list of this account's active server-side sessions, each revocable, plus a
// "log out everywhere else" action. Revoking the current session logs this
// device out on its next request.
export default function SessionsSettings() {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();

  const [sessions, setSessions] = useState<Session[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [busyId, setBusyId] = useState<string | null>(null);
  const [revokingOthers, setRevokingOthers] = useState(false);

  // A revoke that succeeds but cannot refetch swaps the table for the error,
  // which removes the focused button just as a removed row does (#4453).
  const headingRef = useRef<HTMLHeadingElement>(null);
  const revokeFocus = useFocusAfterRemoval(headingRef, error || sessions);

  const refocusFailed = useRefocusAfterFailure(busyId !== null || revokingOthers);

  const refresh = async () => {
    try {
      const response = await getSessions();
      setSessions(response.sessions);
      setError('');
    } catch (err) {
      setError(getErrorMessageOr(err, t('sessions.loadError')));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    void refresh();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Issue #4021: the session waiting on the "biometric sign-in may still work"
  // confirmation.
  const [unlinked, setUnlinked] = useState<{ session: Session; button: HTMLElement } | null>(null);

  const warnedButton = useRef<HTMLElement | null>(null);

  // Revoking a linked session also ends that device's biometric sign-in. An
  // unlinked one cannot, so warn first whenever the account has an enrolled
  // device (or that cannot be checked).
  const requestRevoke = async (session: Session, button: HTMLElement) => {
    if (session.current || session.device_grant_linked) {
      await handleRevoke(session, button);
      return;
    }
    setBusyId(session.id);
    let mayHaveGrant = true;
    try {
      mayHaveGrant = (await getDeviceGrants()).device_grants.length > 0;
    } catch {
      // Unknown: keep the warning.
    }
    if (mayHaveGrant) {
      warnedButton.current = button;
      setUnlinked({ session, button });
      setBusyId(null);
      return;
    }
    await handleRevoke(session, button);
  };

  const handleRevoke = async (session: Session, button: HTMLElement) => {
    setBusyId(session.id);
    try {
      await revokeSession(session.id);
      if (session.current) {
        // Revoking the current session is equivalent to logout: clear local
        // state and follow the provider's logout URL (#4149).
        await logoutAndRedirect();
        return;
      }
      // The current session's "Sign out" is not a neighbour to move to: after
      // the last other session, focus goes to the heading.
      revokeFocus.request(
        (sessions ?? []).filter((s) => !s.current).map((s) => s.id),
        session.id,
      );
      showSuccess(t('sessions.revokeSuccess'));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('sessions.revokeError')));
      refocusFailed(button);
    } finally {
      setBusyId(null);
    }
  };

  const handleRevokeOthers = async (button: HTMLElement) => {
    setRevokingOthers(true);
    try {
      const result = await revokeOtherSessions();
      // The button and every other row go away: straight to the heading.
      revokeFocus.request([], '');
      showSuccess(t('sessions.revokeOthersSuccess', { count: result.revoked }));
      await refresh();
    } catch (err) {
      showError(getErrorMessageOr(err, t('sessions.revokeOthersError')));
      refocusFailed(button);
    } finally {
      setRevokingOthers(false);
    }
  };

  const formatWhen = (iso: string) => formatLocalDateTime(new Date(iso));

  const otherCount = (sessions ?? []).filter((s) => !s.current).length;

  // #3271: two sessions can share a device description and a last-seen minute
  // (several logins from the same browser). Number only the colliding names so
  // every Revoke button still has a distinct accessible name.
  const revokeLabels = new Map<string, string>();
  const seenLabels = new Map<string, number>();
  for (const session of sessions ?? []) {
    if (session.current) continue;
    const device = describeUserAgent(session.user_agent);
    const deviceLabel = device.label || t('sessions.unknownDevice');
    const lastSeen = formatWhen(session.last_seen_at);
    const base = t('sessions.revokeNamed', { device: deviceLabel, lastSeen });
    const occurrence = (seenLabels.get(base) ?? 0) + 1;
    seenLabels.set(base, occurrence);
    revokeLabels.set(
      session.id,
      occurrence === 1
        ? base
        : t('sessions.revokeNamedDuplicate', {
            device: deviceLabel,
            lastSeen,
            number: occurrence,
          }),
    );
  }

  return (
    <Card sx={{ mt: 3 }}>
      <CardContent>
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
          <DevicesIcon color="action" />
          {/* #196: this was the only settings section title not using the
              shared "subtitle1 / h2" pattern (TwoFactorSettings,
              WebhooksSettings, ...); variant="h6" also renders <h6>, jumping
              the heading order h2->h6 between the sibling sections. */}
          <Typography
            ref={headingRef}
            tabIndex={-1}
            variant="subtitle1"
            component="h2"
            sx={{ fontWeight: 500 }}
          >
            {t('sessions.title')}
          </Typography>
        </Box>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
          {t('sessions.description')}
        </Typography>

        {loading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 3 }}>
            <CircularProgress size={24} />
          </Box>
        ) : error ? (
          <Alert severity="error">{error}</Alert>
        ) : sessions && sessions.length > 0 ? (
          <>
            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small" aria-label={t('sessions.title')}>
                <TableHead>
                  <TableRow>
                    <TableCell>{t('sessions.device')}</TableCell>
                    <TableCell>{t('sessions.lastSeen')}</TableCell>
                    <TableCell>{t('sessions.signedIn')}</TableCell>
                    <TableCell align="right">{t('sessions.actions')}</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {sessions.map((session) => {
                    const device = describeUserAgent(session.user_agent);
                    const deviceLabel = device.label || t('sessions.unknownDevice');
                    // #3271: every row's action was named just "Revoke", so a
                    // screen-reader/voice user could not tell the sessions
                    // apart. Name each non-current action with its device and
                    // last-seen time (the current session already says "Sign
                    // out").
                    const revokeLabel = session.current ? undefined : revokeLabels.get(session.id);
                    return (
                      <TableRow key={session.id}>
                        <TableCell>
                          <Box
                            sx={{
                              display: 'flex',
                              alignItems: 'center',
                              gap: 1,
                              flexWrap: 'wrap',
                            }}
                          >
                            {/* #2536: the device description is derived from
                                the stored user-agent, and the Tooltip copies
                                the raw UA into the child's aria-label — data,
                                not UI copy. (With a UA we cannot parse, the
                                visible fallback is a translated string; it is
                                still exempt here because the raw UA shares the
                                element as aria-label.) */}
                            {session.user_agent ? (
                              <Tooltip title={session.user_agent}>
                                <span data-user-content>{deviceLabel}</span>
                              </Tooltip>
                            ) : (
                              <span>{deviceLabel}</span>
                            )}
                            {session.current && (
                              <Chip size="small" color="primary" label={t('sessions.thisDevice')} />
                            )}
                          </Box>
                          {session.ip && (
                            <Typography variant="caption" color="text.secondary">
                              {session.ip}
                            </Typography>
                          )}
                        </TableCell>
                        <TableCell>{formatWhen(session.last_seen_at)}</TableCell>
                        <TableCell>{formatWhen(session.created_at)}</TableCell>
                        <TableCell align="right">
                          <Button
                            ref={revokeFocus.register(session.id)}
                            size="small"
                            color="error"
                            disabled={busyId === session.id}
                            aria-label={revokeLabel}
                            onClick={(e) => void requestRevoke(session, e.currentTarget)}
                          >
                            {session.current ? t('sessions.revokeCurrent') : t('sessions.revoke')}
                          </Button>
                        </TableCell>
                      </TableRow>
                    );
                  })}
                </TableBody>
              </Table>
            </Box>
            {otherCount > 0 && (
              <Box sx={{ mt: 2 }}>
                <Button
                  variant="outlined"
                  color="error"
                  disabled={revokingOthers}
                  onClick={(e) => void handleRevokeOthers(e.currentTarget)}
                >
                  {t('sessions.revokeOthersButton')}
                </Button>
              </Box>
            )}
          </>
        ) : (
          <Typography variant="body2" color="text.secondary">
            {t('sessions.empty')}
          </Typography>
        )}
      </CardContent>
      <ShareConfirmDialog
        open={unlinked !== null}
        title={t('sessions.unlinkedTitle')}
        body={t('sessions.unlinkedWarning')}
        confirmLabel={t('sessions.revoke')}
        onCancel={() => setUnlinked(null)}
        onExited={() => refocusAfterDialog(warnedButton.current)}
        onConfirm={() => {
          const pending = unlinked;
          setUnlinked(null);
          if (pending) void handleRevoke(pending.session, pending.button);
        }}
      />
    </Card>
  );
}
