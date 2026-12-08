import { Alert, Box, Button, Chip, CircularProgress, Stack, Typography } from '@mui/material';
import { useCallback, useEffect, useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type ChannelHealth,
  type ChannelHealthState,
  type DeviceHealth,
  getNotificationHealth,
  type NotificationChannel,
  type NotificationHealth,
  reenableNotificationChannel,
} from '../api/notifications';
import { useSnackbar } from '../context/SnackbarContext';
import { formatDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';

// Per-channel delivery health (issue #3157): whether reminders are actually
// arriving, which channel stopped and why, and a one-click Re-enable that
// clears the failure state and sends a test. Reads counters and reason classes
// only; the server never returns a token, endpoint or message body.

type TFn = ReturnType<typeof useTranslation>['t'];

function stateLabel(t: TFn, state: ChannelHealthState): string {
  switch (state) {
    case 'failing':
      return t('notifications.health.state.failing');
    case 'disabled':
      return t('notifications.health.state.disabled');
    default:
      return t('notifications.health.state.ok');
  }
}

// One literal key per reason class the backend can return, so the key-usage
// scan sees each. An unrecognised class (a newer server) falls back to the
// generic text rather than rendering a raw key.
function reasonLabel(t: TFn, reason: string, status?: number): string {
  switch (reason) {
    case 'auth_rejected':
      return t('notifications.health.reasons.auth_rejected', { status });
    case 'endpoint_not_found':
      return t('notifications.health.reasons.endpoint_not_found', { status });
    case 'rate_limited':
      return t('notifications.health.reasons.rate_limited');
    case 'provider_unavailable':
      return t('notifications.health.reasons.provider_unavailable', { status });
    case 'request_rejected':
      return t('notifications.health.reasons.request_rejected', { status });
    case 'unreachable':
      return t('notifications.health.reasons.unreachable');
    case 'blocked_address':
      return t('notifications.health.reasons.blocked_address');
    case 'not_configured':
      return t('notifications.health.reasons.not_configured');
    default:
      return t('notifications.health.reasons.unknown');
  }
}

function channelName(t: TFn, channel: NotificationChannel): string {
  switch (channel) {
    case 'email':
      return t('notifications.settings.channels.email');
    case 'ntfy':
      return t('notifications.settings.channels.ntfy');
    case 'gotify':
      return t('notifications.settings.channels.gotify');
    default:
      return t('notifications.settings.channels.push');
  }
}

function deviceName(t: TFn, device: DeviceHealth): string {
  if (device.label) return device.label;
  return device.kind === 'fcm'
    ? t('notifications.health.deviceMobile')
    : t('notifications.health.deviceBrowser');
}

const chipColor = {
  ok: 'success',
  failing: 'warning',
  disabled: 'error',
} as const;

interface RowProps {
  name: string;
  item: ChannelHealth | DeviceHealth;
  headingId: string;
  /** Email only: no other usable channel. */
  onlyChannel?: boolean;
  disableThreshold: number;
  busy: boolean;
  onReenable: () => void;
  nested?: boolean;
}

function HealthRow({
  name,
  item,
  headingId,
  onlyChannel,
  disableThreshold,
  busy,
  onReenable,
  nested,
}: RowProps) {
  const { t } = useTranslation();
  const when = (iso: string | null) => (iso ? formatDateTime(new Date(iso)) : null);
  const lastSuccess = when(item.last_success_at);
  const lastFailure = when(item.last_failure_at);
  const reason = item.reason ? reasonLabel(t, item.reason, item.reason_params?.status) : '';
  const stateText = stateLabel(t, item.state);

  return (
    // The row is one labelled group, so a screen reader announces the channel
    // name and its state together before the details.
    <Box component="li" sx={{ listStyle: 'none', py: 1, pl: nested ? 3 : 0 }}>
      <Box role="group" aria-labelledby={headingId}>
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 1,
            flexWrap: 'wrap',
          }}
        >
          <Typography id={headingId} variant="body2" sx={{ fontWeight: 500 }}>
            {name}
          </Typography>
          <Chip size="small" color={chipColor[item.state]} label={stateText} />
        </Box>
        <Typography variant="caption" component="div" sx={{ color: 'text.secondary' }}>
          {lastSuccess
            ? t('notifications.health.lastSuccess', { when: lastSuccess })
            : t('notifications.health.neverDelivered')}
          {lastFailure && ` · ${t('notifications.health.lastFailure', { when: lastFailure })}`}
          {item.consecutive_failures > 0 &&
            ` · ${t('notifications.health.failuresInRow', { count: item.consecutive_failures })}`}
        </Typography>
        {item.state === 'failing' && reason && (
          <Typography variant="caption" component="div" sx={{ color: 'warning.main' }}>
            {t('notifications.health.failingReason', { reason })}
          </Typography>
        )}
        {item.state === 'failing' && onlyChannel && (
          <Alert severity="warning" sx={{ py: 0, mt: 0.5 }}>
            {t('notifications.health.onlyChannelWarning')}
          </Alert>
        )}
        {item.state === 'disabled' && (
          <Alert
            severity="error"
            sx={{ py: 0, mt: 0.5 }}
            action={
              <Button
                color="inherit"
                size="small"
                onClick={onReenable}
                disabled={busy}
                aria-label={t('notifications.health.reenableNamed', { name })}
                sx={{ minHeight: 44, minWidth: 44 }}
              >
                {busy ? t('notifications.health.reenabling') : t('notifications.health.reenable')}
              </Button>
            }
          >
            {t('notifications.health.disabledNotice', {
              count: disableThreshold,
              reason: reason || reasonLabel(t, 'unknown'),
            })}
          </Alert>
        )}
      </Box>
    </Box>
  );
}

export default function NotificationDeliveryHealth() {
  const { t } = useTranslation();
  const { showSuccess, showError } = useSnackbar();
  const idBase = useId();
  const [health, setHealth] = useState<NotificationHealth | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [busyKey, setBusyKey] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setHealth(await getNotificationHealth());
      setLoadError(null);
    } catch (err) {
      setLoadError(getErrorMessageOr(err, t('notifications.health.loadFailed')));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void load();
  }, [load]);

  const reenable = async (
    key: string,
    name: string,
    channel: NotificationChannel,
    device?: DeviceHealth,
  ) => {
    setBusyKey(key);
    try {
      const result = await reenableNotificationChannel(
        channel,
        device ? { kind: device.kind, id: device.id } : undefined,
      );
      setHealth(result.health);
      if (result.ok) {
        showSuccess(t('notifications.health.reenableSuccess', { name }));
      } else {
        showError(
          t('notifications.health.reenableTestFailed', {
            name,
            error: result.error || t('notifications.health.reasons.unknown'),
          }),
        );
      }
    } catch (err) {
      showError(getErrorMessageOr(err, t('notifications.health.reenableFailed')));
    } finally {
      setBusyKey(null);
    }
  };

  return (
    <Box component="section" aria-labelledby={`${idBase}-title`}>
      <Typography
        id={`${idBase}-title`}
        variant="subtitle2"
        component="h3"
        sx={{ fontWeight: 500 }}
      >
        {t('notifications.health.title')}
      </Typography>
      <Typography variant="caption" component="p" sx={{ color: 'text.secondary', mb: 0.5 }}>
        {t('notifications.health.description')}
      </Typography>
      {loading && <CircularProgress size={18} />}
      {loadError && (
        <Alert severity="error" sx={{ py: 0 }}>
          {loadError}
        </Alert>
      )}
      {health && health.channels.length === 0 && (
        <Typography variant="caption" sx={{ color: 'text.secondary', fontStyle: 'italic' }}>
          {t('notifications.health.empty')}
        </Typography>
      )}
      {health && health.channels.length > 0 && (
        <Stack component="ul" sx={{ m: 0, p: 0 }}>
          {health.channels.map((ch) => {
            const name = channelName(t, ch.channel);
            return (
              <Box component="li" key={ch.channel} sx={{ listStyle: 'none' }}>
                <Stack component="ul" sx={{ m: 0, p: 0 }}>
                  <HealthRow
                    name={name}
                    item={ch}
                    headingId={`${idBase}-${ch.channel}`}
                    onlyChannel={ch.only_enabled_channel}
                    disableThreshold={health.disable_threshold}
                    busy={busyKey === ch.channel}
                    // A fully disabled push channel is re-enabled per device below.
                    onReenable={() => void reenable(ch.channel, name, ch.channel)}
                  />
                  {ch.devices.map((device) => {
                    const dName = deviceName(t, device);
                    const key = `${ch.channel}-${device.kind}-${device.id}`;
                    return (
                      <HealthRow
                        key={key}
                        nested
                        name={dName}
                        item={device}
                        headingId={`${idBase}-${key}`}
                        disableThreshold={health.disable_threshold}
                        busy={busyKey === key}
                        onReenable={() => void reenable(key, dName, ch.channel, device)}
                      />
                    );
                  })}
                </Stack>
              </Box>
            );
          })}
        </Stack>
      )}
      {health?.channels.some((c) => c.channel === 'email') && (
        <Typography variant="caption" component="p" sx={{ color: 'text.secondary', mt: 0.5 }}>
          {t('notifications.health.emailBounceNote')}
        </Typography>
      )}
    </Box>
  );
}
