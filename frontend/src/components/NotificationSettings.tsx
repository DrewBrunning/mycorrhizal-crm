import DeleteIcon from '@mui/icons-material/Delete';
import NotificationsIcon from '@mui/icons-material/Notifications';
import NotificationsActiveIcon from '@mui/icons-material/NotificationsActive';
import PhoneIphoneIcon from '@mui/icons-material/PhoneIphone';
import PlayArrowIcon from '@mui/icons-material/PlayArrow';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  CircularProgress,
  Divider,
  FormControlLabel,
  IconButton,
  List,
  ListItem,
  ListItemText,
  Stack,
  Switch,
  TextField,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useId, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  createPushSubscription,
  type DeviceRegistration,
  deleteDeviceRegistration,
  deletePushSubscription,
  getDeviceRegistrations,
  getNotificationConfig,
  getPushSubscriptions,
  type NotificationChannel,
  type NotificationConfig,
  type PushSubscription,
  saveNotificationConfig,
  testNotificationChannel,
} from '../api/notifications';
import { useSnackbar } from '../context/SnackbarContext';
import { useFocusAfterRemoval } from '../hooks/useFocusAfterRemoval';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { browserSupportsPush, subscribeBrowserPush } from '../pushSubscription';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';
import { notificationReasonLabel } from '../utils/notificationReason';
import LoadError from './LoadError';
import NotificationDeliveryHealth from './NotificationDeliveryHealth';

// isPrivateAddressURL does a lightweight client-side check for the most
// common private/loopback targets so the Settings card can warn BEFORE the
// user saves a URL that WEBHOOK_BLOCK_PRIVATE_URLS would silently block.
// It is advisory only — the backend's dialer is the authoritative guard.
function isPrivateAddressURL(raw: string): boolean {
  const trimmed = raw.trim().toLowerCase();
  if (!/^https?:\/\//.test(trimmed)) return false;
  try {
    const hostname = new URL(trimmed).hostname;
    return (
      hostname === 'localhost' ||
      hostname === '127.0.0.1' ||
      hostname === '[::1]' ||
      hostname.endsWith('.localhost') ||
      /^127\./.test(hostname) ||
      /^10\./.test(hostname) ||
      /^192\.168\./.test(hostname) ||
      /^172\.(1[6-9]|2\d|3[01])\./.test(hostname) ||
      hostname === '0.0.0.0'
    );
  } catch {
    return false;
  }
}

export default function NotificationSettings() {
  const { t } = useTranslation();
  // "Send test notification" repeats per channel; each channel's switch label
  // tells them apart (#2920 repeated-name check).
  const ntfyLabelId = useId();
  const gotifyLabelId = useId();
  const pushLabelId = useId();
  const { showSuccess, showError } = useSnackbar();

  const [config, setConfig] = useState<NotificationConfig | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');

  const [ntfyUrl, setNtfyUrl] = useState('');
  const [ntfyTopic, setNtfyTopic] = useState('');
  const [ntfyToken, setNtfyToken] = useState('');
  const [clearNtfyToken, setClearNtfyToken] = useState(false);
  const [gotifyUrl, setGotifyUrl] = useState('');
  const [gotifyToken, setGotifyToken] = useState('');
  const [notifyNtfy, setNotifyNtfy] = useState(false);
  const [notifyGotify, setNotifyGotify] = useState(false);
  const [notifyPush, setNotifyPush] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState('');

  const [testing, setTesting] = useState<NotificationChannel | null>(null);
  const [testResult, setTestResult] = useState<{
    channel: NotificationChannel;
    ok: boolean;
    reason?: string;
    reason_params?: { status?: number };
    /** Client-side request failure, already translated; never a server diagnostic. */
    clientError?: string;
  } | null>(null);

  const [subscriptions, setSubscriptions] = useState<PushSubscription[]>([]);
  const [subsLoading, setSubsLoading] = useState(false);
  const [subsLoaded, setSubsLoaded] = useState(false);
  const [subsError, setSubsError] = useState('');
  const [enablingPush, setEnablingPush] = useState(false);

  const [devices, setDevices] = useState<DeviceRegistration[]>([]);
  const [devicesLoading, setDevicesLoading] = useState(false);
  const [devicesLoaded, setDevicesLoaded] = useState(false);
  const [devicesError, setDevicesError] = useState('');

  const subsHeadingRef = useRef<HTMLHeadingElement>(null);
  const devicesHeadingRef = useRef<HTMLHeadingElement>(null);
  const subsFocus = useFocusAfterRemoval(subsHeadingRef, subscriptions, !subsLoading);
  const devicesFocus = useFocusAfterRemoval(devicesHeadingRef, devices, !devicesLoading);

  // The name shown for a device that was registered without a label.
  const deviceName = (label: string | undefined, client?: DeviceRegistration['client']) => {
    if (label) return label;
    switch (client) {
      case undefined:
        return t('notifications.settings.push.browserDevice');
      case 'fcm':
        return t('notifications.settings.push.androidDevice');
      case 'apns':
        return t('notifications.settings.push.appleDevice');
      default:
        return t('notifications.settings.push.unknownDevice');
    }
  };

  const loadConfig = useCallback(async () => {
    setLoading(true);
    try {
      setLoadError('');
      const data = await getNotificationConfig();
      setConfig(data);
      setNtfyUrl(data.ntfy_url || '');
      setNtfyTopic(data.ntfy_topic || '');
      setNtfyToken('');
      setClearNtfyToken(false);
      setGotifyUrl(data.gotify_url || '');
      setGotifyToken('');
      setNotifyNtfy(data.notify_ntfy);
      setNotifyGotify(data.notify_gotify);
      setNotifyPush(data.notify_push);
    } catch (err) {
      setConfig(null);
      setLoadError(getErrorMessageOr(err, t('notifications.settings.loadError')));
    } finally {
      setLoading(false);
    }
  }, [t]);

  const loadSubscriptions = useCallback(async () => {
    setSubsLoading(true);
    setSubsLoaded(false);
    setSubsError('');
    try {
      setSubscriptions(await getPushSubscriptions());
      setSubsLoaded(true);
    } catch (err) {
      // Device list failure is non-fatal; the rest of the card still works,
      // but the list must not claim there are no devices.
      setSubsError(getErrorMessageOr(err, t('notifications.settings.push.devicesLoadFailed')));
    } finally {
      setSubsLoading(false);
    }
  }, [t]);

  const loadDevices = useCallback(async () => {
    setDevicesLoading(true);
    setDevicesLoaded(false);
    setDevicesError('');
    try {
      setDevices(await getDeviceRegistrations());
      setDevicesLoaded(true);
    } catch (err) {
      // Mobile device list failure is non-fatal; the rest of the card still
      // works, but the list must not claim there are no devices.
      setDevicesError(
        getErrorMessageOr(err, t('notifications.settings.push.mobileDevicesLoadFailed')),
      );
    } finally {
      setDevicesLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void loadConfig();
    void loadSubscriptions();
    void loadDevices();
  }, [loadConfig, loadSubscriptions, loadDevices]);

  const applySavedConfig = (saved: NotificationConfig) => {
    setConfig(saved);
    setNtfyUrl(saved.ntfy_url);
    setNtfyTopic(saved.ntfy_topic);
    setNtfyToken('');
    setClearNtfyToken(false);
    setGotifyUrl(saved.gotify_url);
    setGotifyToken('');
    setNotifyNtfy(saved.notify_ntfy);
    setNotifyGotify(saved.notify_gotify);
    setNotifyPush(saved.notify_push);
  };

  const refocus = useRefocusAfterFailure(`${saving}:${testing}:${enablingPush}`);

  const handleSave = async () => {
    if (!config) return;
    setSaving(true);
    setSaveError('');
    setTestResult(null);
    try {
      const saved = await saveNotificationConfig({
        ntfy_url: ntfyUrl.trim(),
        ntfy_topic: ntfyTopic.trim(),
        ntfy_token: ntfyToken.trim() || undefined,
        clear_ntfy_token: clearNtfyToken || undefined,
        gotify_url: gotifyUrl.trim(),
        gotify_token: gotifyToken.trim() || undefined,
        notify_ntfy: notifyNtfy,
        notify_gotify: notifyGotify,
        notify_push: notifyPush,
      });
      applySavedConfig(saved);
      showSuccess(t('notifications.settings.saved'));
    } catch (err) {
      const msg = getErrorMessageOr(err, t('notifications.settings.saveFailed'));
      setSaveError(msg);
    } finally {
      setSaving(false);
    }
  };

  const handleTest = async (channel: NotificationChannel) => {
    if (!config) return;
    setTesting(channel);
    setTestResult(null);
    setSaveError('');
    try {
      // For the push-style channels, save first so the test uses what the user
      // is looking at, not the stale stored config.
      if (channel !== 'push') {
        const saved = await saveNotificationConfig({
          ntfy_url: ntfyUrl.trim(),
          ntfy_topic: ntfyTopic.trim(),
          ntfy_token: ntfyToken.trim() || undefined,
          clear_ntfy_token: clearNtfyToken || undefined,
          gotify_url: gotifyUrl.trim(),
          gotify_token: gotifyToken.trim() || undefined,
          notify_ntfy: notifyNtfy,
          notify_gotify: notifyGotify,
          notify_push: notifyPush,
        });
        applySavedConfig(saved);
      }
      const result = await testNotificationChannel(channel);
      setTestResult({
        channel,
        ok: result.ok,
        reason: result.reason,
        reason_params: result.reason_params,
      });
    } catch (err) {
      setTestResult({
        channel,
        ok: false,
        clientError: getErrorMessageOr(err, t('notifications.settings.testFailed')),
      });
    } finally {
      setTesting(null);
    }
  };

  const handleEnablePush = async () => {
    if (!config) return;
    setEnablingPush(true);
    setSaveError('');
    try {
      const sub = await subscribeBrowserPush(config.vapid_public_key);
      await createPushSubscription(sub);
      await loadSubscriptions();
      showSuccess(t('notifications.settings.pushEnabled'));
    } catch (err) {
      const msg =
        err instanceof Error && err.message === 'push denied'
          ? t('notifications.settings.pushPermissionDenied')
          : err instanceof Error && err.message === 'push unsupported'
            ? t('notifications.settings.pushUnsupported')
            : getErrorMessageOr(err, t('notifications.settings.pushEnableFailed'));
      setSaveError(msg);
    } finally {
      setEnablingPush(false);
    }
  };

  const handleDeleteDevice = async (sub: PushSubscription) => {
    if (
      !window.confirm(
        t('notifications.settings.deleteDeviceConfirm', {
          label: deviceName(sub.device_label),
        }),
      )
    ) {
      return;
    }
    try {
      await deletePushSubscription(sub.id);
      subsFocus.request(
        subscriptions.map((s) => s.id),
        sub.id,
      );
      setSubscriptions((prev) => prev.filter((s) => s.id !== sub.id));
      showSuccess(t('notifications.settings.deviceDeleted'));
    } catch (err) {
      showError(getErrorMessageOr(err, t('notifications.settings.deviceDeleteFailed')));
    }
  };

  const handleDeleteMobileDevice = async (device: DeviceRegistration) => {
    if (
      !window.confirm(
        t('notifications.settings.deleteDeviceConfirm', {
          label: deviceName(device.device_label, device.client),
        }),
      )
    ) {
      return;
    }
    try {
      await deleteDeviceRegistration(device.id);
      devicesFocus.request(
        devices.map((d) => d.id),
        device.id,
      );
      setDevices((prev) => prev.filter((d) => d.id !== device.id));
      showSuccess(t('notifications.settings.deviceDeleted'));
    } catch (err) {
      showError(getErrorMessageOr(err, t('notifications.settings.deviceDeleteFailed')));
    }
  };

  const ntfyPrivate = isPrivateAddressURL(ntfyUrl);
  const gotifyPrivate = isPrivateAddressURL(gotifyUrl);
  // Unknown is not zero: only disable the push test once both lists loaded
  // successfully and are empty.
  const noKnownPushDevices =
    subsLoaded && devicesLoaded && subscriptions.length === 0 && devices.length === 0;

  // Device lists load separately from the channel config, so they stay
  // visible even when the config GET failed (issue #4126).
  const deviceLists = (
    <>
      <Box sx={{ mt: 1.5 }}>
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            mb: 0.5,
          }}
        >
          <Typography
            ref={subsHeadingRef}
            tabIndex={-1}
            component="h3"
            variant="caption"
            sx={{
              color: 'text.secondary',
            }}
          >
            {t('notifications.settings.push.devices')}
          </Typography>
          {subsLoading && <CircularProgress size={14} />}
        </Box>
        {subsError ? (
          <LoadError message={subsError} onRetry={() => void loadSubscriptions()} />
        ) : subscriptions.length > 0 ? (
          <List dense sx={{ py: 0 }}>
            {subscriptions.map((sub) => (
              <ListItem
                key={sub.id}
                sx={{ px: 0, py: 0.5 }}
                secondaryAction={
                  <IconButton
                    ref={subsFocus.register(sub.id)}
                    edge="end"
                    size="small"
                    color="error"
                    onClick={() => void handleDeleteDevice(sub)}
                    title={t('notifications.settings.push.removeDevice')}
                    aria-label={t('notifications.settings.push.removeDeviceNamed', {
                      name: deviceName(sub.device_label),
                    })}
                  >
                    <DeleteIcon fontSize="small" />
                  </IconButton>
                }
              >
                <ListItemText
                  primary={deviceName(sub.device_label)}
                  secondary={formatLocalDateTime(new Date(sub.created_at))}
                  slotProps={{
                    primary: { component: 'div', variant: 'body2' },
                    secondary: { component: 'div', variant: 'caption' },
                  }}
                />
              </ListItem>
            ))}
          </List>
        ) : subsLoaded ? (
          <Typography
            variant="caption"
            sx={{
              color: 'text.secondary',
              fontStyle: 'italic',
            }}
          >
            {t('notifications.settings.push.noDevices')}
          </Typography>
        ) : null}
        {config && (
          <Box sx={{ mt: 1 }}>
            <Button
              variant="outlined"
              size="small"
              startIcon={<PlayArrowIcon />}
              onClick={(e) => {
                refocus(e.currentTarget);
                void handleTest('push');
              }}
              aria-describedby={pushLabelId}
              disabled={testing === 'push' || !notifyPush || noKnownPushDevices}
            >
              {testing === 'push'
                ? t('notifications.settings.testing')
                : t('notifications.settings.test')}
            </Button>
          </Box>
        )}
      </Box>

      <Box sx={{ mt: 1.5 }}>
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            justifyContent: 'space-between',
            mb: 0.5,
          }}
        >
          <Typography
            ref={devicesHeadingRef}
            tabIndex={-1}
            component="h3"
            variant="caption"
            sx={{
              color: 'text.secondary',
            }}
          >
            {t('notifications.settings.push.mobileDevicesTitle')}
          </Typography>
          {devicesLoading && <CircularProgress size={14} />}
        </Box>
        {devicesError ? (
          <LoadError message={devicesError} onRetry={() => void loadDevices()} />
        ) : devices.length > 0 ? (
          <List dense sx={{ py: 0 }}>
            {devices.map((device) => (
              <ListItem
                key={device.id}
                sx={{ px: 0, py: 0.5 }}
                secondaryAction={
                  <IconButton
                    ref={devicesFocus.register(device.id)}
                    edge="end"
                    size="small"
                    color="error"
                    onClick={() => void handleDeleteMobileDevice(device)}
                    title={t('notifications.settings.push.removeDevice')}
                    aria-label={t('notifications.settings.push.removeDeviceNamed', {
                      name: deviceName(device.device_label, device.client),
                    })}
                  >
                    <DeleteIcon fontSize="small" />
                  </IconButton>
                }
              >
                <PhoneIphoneIcon fontSize="small" sx={{ mr: 1, color: 'text.secondary' }} />
                <ListItemText
                  primary={deviceName(device.device_label, device.client)}
                  secondary={formatLocalDateTime(new Date(device.created_at))}
                  slotProps={{
                    primary: { component: 'div', variant: 'body2' },
                    secondary: { component: 'div', variant: 'caption' },
                  }}
                />
              </ListItem>
            ))}
          </List>
        ) : devicesLoaded ? (
          <Typography
            variant="caption"
            sx={{
              color: 'text.secondary',
              fontStyle: 'italic',
            }}
          >
            {t('notifications.settings.push.noMobileDevices')}
          </Typography>
        ) : null}
      </Box>
    </>
  );

  return (
    <Card sx={{ mb: 2 }}>
      <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
          <NotificationsActiveIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('notifications.settings.title')}
          </Typography>
        </Box>
        <Divider sx={{ mb: 1.5 }} />

        {loading ? (
          <CircularProgress size={24} />
        ) : (
          <Stack spacing={2}>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('notifications.settings.description')}
            </Typography>

            {!config ? (
              <LoadError
                message={loadError || t('notifications.settings.loadError')}
                onRetry={() => void loadConfig()}
              />
            ) : (
              <>
                {saveError && (
                  <Alert severity="error" sx={{ py: 0 }}>
                    {saveError}
                  </Alert>
                )}

                {/* ntfy */}
                <Box>
                  <FormControlLabel
                    control={
                      <Switch
                        checked={notifyNtfy}
                        onChange={(e) => setNotifyNtfy(e.target.checked)}
                        size="small"
                      />
                    }
                    label={<span id={ntfyLabelId}>{t('notifications.settings.ntfy.enable')}</span>}
                  />
                  <Stack spacing={1.5} sx={{ mt: 1 }}>
                    <TextField
                      label={t('notifications.settings.ntfy.url')}
                      value={ntfyUrl}
                      onChange={(e) => {
                        setNtfyUrl(e.target.value);
                        setSaveError('');
                        setTestResult(null);
                      }}
                      fullWidth
                      size="small"
                      placeholder="https://ntfy.sh"
                      slotProps={{ htmlInput: { translate: 'no' } }}
                      helperText={t('notifications.settings.ntfy.urlHint')}
                    />
                    <TextField
                      label={t('notifications.settings.ntfy.topic')}
                      value={ntfyTopic}
                      onChange={(e) => {
                        setNtfyTopic(e.target.value);
                        setSaveError('');
                        setTestResult(null);
                      }}
                      fullWidth
                      size="small"
                      placeholder="my-reminders"
                      slotProps={{ htmlInput: { translate: 'no' } }}
                    />
                    <TextField
                      label={t('notifications.settings.ntfy.token')}
                      type="password"
                      value={ntfyToken}
                      onChange={(e) => {
                        setNtfyToken(e.target.value);
                        setClearNtfyToken(false);
                        setSaveError('');
                        setTestResult(null);
                      }}
                      fullWidth
                      size="small"
                      helperText={
                        clearNtfyToken
                          ? t('notifications.settings.ntfy.tokenHintRemoving')
                          : config?.ntfy_has_token
                            ? t('notifications.settings.ntfy.tokenHintExisting')
                            : t('notifications.settings.ntfy.tokenHintNew')
                      }
                    />
                    {config?.ntfy_has_token && !clearNtfyToken && (
                      <Box>
                        <Button
                          size="small"
                          color="warning"
                          onClick={() => {
                            setClearNtfyToken(true);
                            setNtfyToken('');
                            setSaveError('');
                            setTestResult(null);
                          }}
                        >
                          {t('notifications.settings.ntfy.tokenRemove')}
                        </Button>
                      </Box>
                    )}
                    {ntfyPrivate && (
                      <Alert severity="warning" sx={{ py: 0 }}>
                        {t('notifications.settings.privateUrlWarning')}
                      </Alert>
                    )}
                    <Box>
                      <Button
                        variant="outlined"
                        size="small"
                        startIcon={<PlayArrowIcon />}
                        onClick={(e) => {
                          refocus(e.currentTarget);
                          void handleTest('ntfy');
                        }}
                        aria-describedby={ntfyLabelId}
                        disabled={
                          testing === 'ntfy' || !notifyNtfy || !ntfyUrl.trim() || !ntfyTopic.trim()
                        }
                      >
                        {testing === 'ntfy'
                          ? t('notifications.settings.testing')
                          : t('notifications.settings.test')}
                      </Button>
                    </Box>
                  </Stack>
                </Box>

                {/* Gotify */}
                <Divider />
                <Box>
                  <FormControlLabel
                    control={
                      <Switch
                        checked={notifyGotify}
                        onChange={(e) => setNotifyGotify(e.target.checked)}
                        size="small"
                      />
                    }
                    label={
                      <span id={gotifyLabelId}>{t('notifications.settings.gotify.enable')}</span>
                    }
                  />
                  <Stack spacing={1.5} sx={{ mt: 1 }}>
                    <TextField
                      label={t('notifications.settings.gotify.url')}
                      value={gotifyUrl}
                      onChange={(e) => {
                        setGotifyUrl(e.target.value);
                        setSaveError('');
                        setTestResult(null);
                      }}
                      fullWidth
                      size="small"
                      placeholder="http://gotify:8080"
                      slotProps={{ htmlInput: { translate: 'no' } }}
                      helperText={t('notifications.settings.gotify.urlHint')}
                    />
                    <TextField
                      label={t('notifications.settings.gotify.token')}
                      type="password"
                      value={gotifyToken}
                      onChange={(e) => {
                        setGotifyToken(e.target.value);
                        setSaveError('');
                        setTestResult(null);
                      }}
                      fullWidth
                      size="small"
                      helperText={
                        config?.gotify_has_token
                          ? t('notifications.settings.gotify.tokenHintExisting')
                          : t('notifications.settings.gotify.tokenHintNew')
                      }
                    />
                    {gotifyPrivate && (
                      <Alert severity="warning" sx={{ py: 0 }}>
                        {t('notifications.settings.privateUrlWarning')}
                      </Alert>
                    )}
                    <Box>
                      <Button
                        variant="outlined"
                        size="small"
                        startIcon={<PlayArrowIcon />}
                        onClick={(e) => {
                          refocus(e.currentTarget);
                          void handleTest('gotify');
                        }}
                        aria-describedby={gotifyLabelId}
                        disabled={
                          testing === 'gotify' ||
                          !notifyGotify ||
                          !gotifyUrl.trim() ||
                          (!gotifyToken.trim() && !config?.gotify_has_token)
                        }
                      >
                        {testing === 'gotify'
                          ? t('notifications.settings.testing')
                          : t('notifications.settings.test')}
                      </Button>
                    </Box>
                  </Stack>
                </Box>

                {/* Web Push */}
                <Divider />
                <Box>
                  <FormControlLabel
                    control={
                      <Switch
                        checked={notifyPush}
                        onChange={(e) => setNotifyPush(e.target.checked)}
                        size="small"
                      />
                    }
                    label={<span id={pushLabelId}>{t('notifications.settings.push.enable')}</span>}
                  />
                  <Typography
                    variant="body2"
                    sx={{
                      color: 'text.secondary',
                      mt: 0.5,
                    }}
                  >
                    {t('notifications.settings.push.description')}
                  </Typography>
                  <Stack direction="row" spacing={1} sx={{ mt: 1 }}>
                    <Button
                      variant="outlined"
                      size="small"
                      startIcon={<NotificationsIcon />}
                      onClick={(e) => {
                        refocus(e.currentTarget);
                        void handleEnablePush();
                      }}
                      disabled={enablingPush || !browserSupportsPush()}
                    >
                      {enablingPush
                        ? t('notifications.settings.push.enabling')
                        : t('notifications.settings.push.enableButton')}
                    </Button>
                  </Stack>

                  {deviceLists}
                </Box>

                {testResult && (
                  <Alert severity={testResult.ok ? 'success' : 'warning'} sx={{ py: 0 }}>
                    {testResult.ok
                      ? t('notifications.settings.testSuccess', {
                          channel: t(`notifications.settings.channels.${testResult.channel}`),
                        })
                      : t('notifications.settings.testFailed', {
                          error: testResult.reason
                            ? notificationReasonLabel(
                                t,
                                testResult.reason,
                                testResult.reason_params?.status,
                              )
                            : (testResult.clientError ?? notificationReasonLabel(t, undefined)),
                        })}
                  </Alert>
                )}

                <Box>
                  <Button
                    variant="contained"
                    size="small"
                    onClick={(e) => {
                      refocus(e.currentTarget);
                      void handleSave();
                    }}
                    disabled={saving}
                  >
                    {saving ? t('common.saving') : t('notifications.settings.saveButton')}
                  </Button>
                </Box>
              </>
            )}

            {!config && deviceLists}

            <Divider />
            <NotificationDeliveryHealth />
          </Stack>
        )}
      </CardContent>
    </Card>
  );
}
