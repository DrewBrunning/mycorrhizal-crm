import AddIcon from '@mui/icons-material/Add';
import CalendarMonthIcon from '@mui/icons-material/CalendarMonth';
import DeleteIcon from '@mui/icons-material/Delete';
import EditIcon from '@mui/icons-material/Edit';
import SyncIcon from '@mui/icons-material/Sync';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  Divider,
  FormControlLabel,
  IconButton,
  List,
  ListItem,
  ListItemText,
  Stack,
  Switch,
  TextField,
  Tooltip,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type CalendarSubscription,
  createCalendarSubscription,
  deleteCalendarSubscription,
  getCalendarSubscriptions,
  syncCalendarSubscription,
  updateCalendarSubscription,
} from '../api/calendars';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { formatLocalDate, formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';
import { daysSince, terminalReasonKey } from '../utils/syncHealth';
import GlossaryText from './GlossaryText';
import LoadError from './LoadError';

interface CalendarFormState {
  name: string;
  url: string;
  username: string;
  password: string;
  sync_enabled: boolean;
  past_days: string;
  future_days: string;
}

const emptyForm = (): CalendarFormState => ({
  name: '',
  url: '',
  username: '',
  password: '',
  sync_enabled: true,
  past_days: '5',
  future_days: '10',
});

export default function CalendarSyncSettings() {
  const { t } = useTranslation();
  const [calendars, setCalendars] = useState<CalendarSubscription[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  // The list-load failure is its own state (not `error`, the dismissible mutation banner).
  const [loadError, setLoadError] = useState('');
  const [success, setSuccess] = useState('');

  const [dialogOpen, setDialogOpen] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [editingHasPassword, setEditingHasPassword] = useState(false);
  const [editingUsername, setEditingUsername] = useState('');
  const [form, setForm] = useState<CalendarFormState>(emptyForm());
  const [saving, setSaving] = useState(false);
  const [dialogError, setDialogError] = useState('');

  const [deleteDialogOpen, setDeleteDialogOpen] = useState(false);
  const [calendarToDelete, setCalendarToDelete] = useState<CalendarSubscription | null>(null);
  const [deleting, setDeleting] = useState(false);

  const [syncing, setSyncing] = useState<Record<number, boolean>>({});

  const loadCalendars = useCallback(async () => {
    try {
      setLoading(true);
      setLoadError('');
      const data = await getCalendarSubscriptions();
      setCalendars(data);
    } catch (err) {
      setLoadError(getErrorMessageOr(err, t('settings.calendarSync.loadError')));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void loadCalendars();
  }, [loadCalendars]);

  const openCreate = () => {
    setEditingId(null);
    setEditingHasPassword(false);
    setEditingUsername('');
    setForm(emptyForm());
    setDialogError('');
    setDialogOpen(true);
  };

  const openEdit = (cal: CalendarSubscription) => {
    setEditingId(cal.id);
    setEditingHasPassword(cal.has_password);
    setEditingUsername(cal.username);
    setForm({
      name: cal.name,
      url: cal.url,
      username: cal.username,
      password: '',
      sync_enabled: cal.sync_enabled,
      past_days: String(cal.past_days),
      future_days: String(cal.future_days),
    });
    setDialogError('');
    setDialogOpen(true);
  };

  const resetDialog = () => {
    setDialogError('');
    setDialogOpen(false);
  };

  const parseDays = (value: string, fallback: number) => {
    const parsed = Number.parseInt(value, 10);
    return Number.isFinite(parsed) && parsed >= 0 ? parsed : fallback;
  };

  // A save in flight owns the dialog: closing it would hide the inline error
  // and throw away the typed input (#4439).
  const closeDialog = () => {
    if (!saving) resetDialog();
  };

  const handleSave = async () => {
    setSaving(true);
    setError('');
    setDialogError('');
    setSuccess('');
    const input = {
      name: form.name.trim(),
      url: form.url.trim(),
      username: form.username.trim(),
      password: form.password,
      // Clear a stored password when the user removed the username of a
      // previously protected calendar and left the password empty. Calendars
      // that never had a username (password-only auth) are not affected.
      clear_password:
        editingId !== null &&
        editingHasPassword &&
        editingUsername !== '' &&
        form.username.trim() === '' &&
        form.password === '',
      sync_enabled: form.sync_enabled,
      past_days: parseDays(form.past_days, 5),
      future_days: parseDays(form.future_days, 10),
    };
    let created: CalendarSubscription | undefined;
    try {
      if (editingId !== null) {
        const updated = await updateCalendarSubscription(editingId, input);
        setCalendars((prev) => prev.map((c) => (c.id === editingId ? updated : c)));
        resetDialog();
      } else {
        const added = await createCalendarSubscription(input);
        setCalendars((prev) => [...prev, added]);
        created = added;
        resetDialog();
      }
    } catch (err) {
      setDialogError(getErrorMessageOr(err, t('settings.calendarSync.saveError')));
    } finally {
      setSaving(false);
    }
    // Trigger the first sync right away so the user gets feedback. It runs
    // after `saving` is cleared, so it never locks a dialog opened meanwhile.
    if (created) await handleSync(created);
  };

  const handleDeleteClick = (cal: CalendarSubscription) => {
    setCalendarToDelete(cal);
    setDeleteDialogOpen(true);
  };

  const refocus = useRefocusAfterFailure(`${Object.values(syncing).join()}:${deleting}:${loading}`);

  const handleDeleteConfirm = async () => {
    if (!calendarToDelete) return;
    setDeleting(true);
    try {
      await deleteCalendarSubscription(calendarToDelete.id);
      setCalendars((prev) => prev.filter((c) => c.id !== calendarToDelete.id));
      setDeleteDialogOpen(false);
      setCalendarToDelete(null);
    } catch (err) {
      setError(getErrorMessageOr(err, t('settings.calendarSync.deleteError')));
      setDeleteDialogOpen(false);
    } finally {
      setDeleting(false);
    }
  };

  const handleSync = async (cal: CalendarSubscription) => {
    setSyncing((prev) => ({ ...prev, [cal.id]: true }));
    setSuccess('');
    setError('');
    try {
      const result = await syncCalendarSubscription(cal.id);
      setSuccess(
        t('settings.calendarSync.syncSuccess', {
          created: result.created,
          updated: result.updated,
          skipped: result.skipped,
        }),
      );
    } catch (err) {
      setError(getErrorMessageOr(err, t('settings.calendarSync.syncError')));
    } finally {
      setSyncing((prev) => ({ ...prev, [cal.id]: false }));
      await loadCalendars();
    }
  };

  const formatLastSync = (cal: CalendarSubscription) => {
    if (!cal.last_synced_at) return t('settings.calendarSync.neverSynced');
    return t('settings.calendarSync.lastSynced', {
      date: formatLocalDateTime(new Date(cal.last_synced_at)),
    });
  };

  // Staleness line (INT-04 #467 action 6): stays useful even when the failure
  // classification is wrong — "last successful sync N days ago".
  const staleLine = (lastSuccessAt: string | null) => {
    const days = daysSince(lastSuccessAt);
    if (days === null) return t('settings.syncHealth.neverSucceeded');
    if (days >= 2) return t('settings.syncHealth.staleDays', { count: days });
    return t('settings.syncHealth.staleRecent', {
      date: formatLocalDate(lastSuccessAt as string),
    });
  };

  // Terminal-failure notice (INT-04 #467): a permanent error stopped the sync.
  // Rendered as a prominent error Alert with an actionable, reason-specific
  // message plus the staleness line. Returns null when not terminal.
  const renderTerminalNotice = (cal: CalendarSubscription) => {
    if (!cal.terminal_failure_at) return null;
    return (
      <Alert severity="error" sx={{ mt: 0.5, py: 0 }} icon={false}>
        <Typography variant="caption" sx={{ fontWeight: 600, display: 'block' }}>
          {t('settings.syncHealth.terminalTitle')}
        </Typography>
        <Typography variant="caption" component="span" sx={{ display: 'block' }}>
          {t(terminalReasonKey(cal.terminal_reason, cal.terminal_reason_params), {
            url: cal.terminal_reason_params?.url,
          })}
        </Typography>
        <Typography variant="caption" component="span" sx={{ display: 'block' }}>
          {staleLine(cal.last_success_at)}
        </Typography>
      </Alert>
    );
  };

  // Sync-health line (issue #390): a standing failure shows how long it has
  // been failing and when it last worked; a healthy sync shows the last run's
  // tallies. Returns null when there is nothing useful to say yet.
  const renderHealthLine = (cal: CalendarSubscription) => {
    // A terminal failure has its own dedicated notice — don't also show the
    // generic "failing since" line.
    if (cal.terminal_failure_at) return null;
    if (cal.consecutive_failures > 0) {
      const since = cal.incident_first_failure_at
        ? formatLocalDateTime(new Date(cal.incident_first_failure_at))
        : t('settings.calendarSync.neverSynced');
      const lastGood = cal.last_success_at
        ? t('settings.calendarSync.healthLastSuccess', {
            date: formatLocalDateTime(new Date(cal.last_success_at)),
          })
        : t('settings.calendarSync.healthNeverSucceeded');
      return (
        <Typography
          variant="caption"
          color="error"
          component="span"
          sx={{
            display: 'block',
          }}
        >
          {t('settings.calendarSync.healthFailing', {
            since,
            count: cal.consecutive_failures,
          })}{' '}
          · {lastGood}
        </Typography>
      );
    }
    if (cal.last_sync_status === 'success' && Object.keys(cal.last_run_stats).length > 0) {
      return (
        <Typography
          variant="caption"
          component="span"
          sx={{
            color: 'text.secondary',
            display: 'block',
          }}
        >
          {t('settings.calendarSync.healthLastRun', {
            created: cal.last_run_stats.created ?? 0,
            updated: cal.last_run_stats.updated ?? 0,
            skipped: cal.last_run_stats.skipped ?? 0,
          })}
        </Typography>
      );
    }
    return null;
  };

  return (
    <>
      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box
            sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mb: 1 }}
          >
            <Box sx={{ display: 'flex', alignItems: 'center' }}>
              <CalendarMonthIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
              <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
                {t('settings.calendarSync.title')}
              </Typography>
            </Box>
            <Button
              variant="contained"
              color="primary"
              size="small"
              startIcon={<AddIcon />}
              onClick={openCreate}
            >
              {t('settings.calendarSync.add')}
            </Button>
          </Box>
          <Divider sx={{ mb: 1.5 }} />

          <Stack spacing={1.5}>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              <GlossaryText text={t('settings.calendarSync.description')} terms={['caldav']} />
            </Typography>
            {loadError && <LoadError message={loadError} onRetry={() => void loadCalendars()} />}
            {error && (
              <Alert severity="error" sx={{ py: 0 }} onClose={() => setError('')}>
                {error}
              </Alert>
            )}
            {success && (
              <Alert severity="success" sx={{ py: 0 }} onClose={() => setSuccess('')}>
                {success}
              </Alert>
            )}

            {loading && calendars.length === 0 ? (
              <Box sx={{ display: 'flex', justifyContent: 'center', py: 2 }}>
                <CircularProgress size={24} />
              </Box>
            ) : calendars.length === 0 && loadError ? null : calendars.length === 0 ? (
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                  fontStyle: 'italic',
                }}
              >
                {t('settings.calendarSync.empty')}
              </Typography>
            ) : (
              <List dense disablePadding>
                {calendars.map((cal) => (
                  <ListItem
                    key={cal.id}
                    divider
                    secondaryAction={
                      <Stack direction="row" spacing={0.5}>
                        <Tooltip title={t('settings.calendarSync.syncNow')}>
                          <span>
                            <IconButton
                              size="small"
                              onClick={(e) => {
                                refocus(e.currentTarget);
                                void handleSync(cal);
                              }}
                              disabled={!!syncing[cal.id]}
                              aria-label={t('settings.calendarSync.syncNow')}
                            >
                              {syncing[cal.id] ? (
                                <CircularProgress size={18} />
                              ) : (
                                <SyncIcon fontSize="small" />
                              )}
                            </IconButton>
                          </span>
                        </Tooltip>
                        <IconButton
                          size="small"
                          onClick={() => openEdit(cal)}
                          aria-label={t('common.editNamed', { name: cal.name })}
                        >
                          <EditIcon fontSize="small" />
                        </IconButton>
                        <IconButton
                          size="small"
                          onClick={() => handleDeleteClick(cal)}
                          aria-label={t('common.deleteNamed', { name: cal.name })}
                        >
                          <DeleteIcon fontSize="small" />
                        </IconButton>
                      </Stack>
                    }
                  >
                    <ListItemText
                      slotProps={{ secondary: { component: 'div' } }}
                      primary={
                        <Stack
                          direction="row"
                          spacing={1}
                          sx={{
                            alignItems: 'center',
                          }}
                        >
                          <Typography variant="body2" sx={{ fontWeight: 500 }}>
                            {cal.name}
                          </Typography>
                          {!cal.sync_enabled && (
                            <Chip size="small" label={t('settings.calendarSync.disabled')} />
                          )}
                          {cal.last_sync_status === 'error' && (
                            <Tooltip title={cal.last_sync_error}>
                              <Chip
                                size="small"
                                color="error"
                                label={
                                  cal.consecutive_failures > 1
                                    ? t('settings.calendarSync.syncFailedCount', {
                                        count: cal.consecutive_failures,
                                      })
                                    : t('settings.calendarSync.syncFailed')
                                }
                              />
                            </Tooltip>
                          )}
                        </Stack>
                      }
                      secondary={
                        <>
                          <Typography
                            variant="caption"
                            component="span"
                            sx={{
                              color: 'text.secondary',
                              display: 'block',
                            }}
                          >
                            {cal.url} — {formatLastSync(cal)}
                          </Typography>
                          {renderHealthLine(cal)}
                          {renderTerminalNotice(cal)}
                        </>
                      }
                    />
                  </ListItem>
                ))}
              </List>
            )}
          </Stack>
        </CardContent>
      </Card>

      <Dialog open={dialogOpen} onClose={closeDialog} maxWidth="sm" fullWidth>
        <DialogTitle>
          {editingId !== null
            ? t('settings.calendarSync.editTitle')
            : t('settings.calendarSync.addTitle')}
        </DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ mt: 1 }}>
            {dialogError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {dialogError}
              </Alert>
            )}
            <Alert severity="info" role="status" sx={{ py: 0.5 }}>
              {t('settings.calendarSync.dialogInfo')}
            </Alert>
            <TextField
              label={t('settings.calendarSync.name')}
              value={form.name}
              onChange={(e) => setForm((prev) => ({ ...prev, name: e.target.value }))}
              fullWidth
              required
              size="small"
            />
            <TextField
              label={t('settings.calendarSync.url')}
              value={form.url}
              onChange={(e) => setForm((prev) => ({ ...prev, url: e.target.value }))}
              fullWidth
              required
              size="small"
              placeholder="https://cloud.example.com/remote.php/dav/calendars/user/personal/"
              helperText={t('settings.calendarSync.urlHelp')}
            />
            {form.url.trim().toLowerCase().startsWith('http://') &&
              (form.username.trim() !== '' || form.password !== '' || editingHasPassword) && (
                <Alert severity="warning" sx={{ py: 0.5 }}>
                  {t('settings.calendarSync.insecureUrlWarning')}
                </Alert>
              )}
            <Box
              sx={{ display: 'grid', gap: 1.5, gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' } }}
            >
              <TextField
                label={t('settings.calendarSync.username')}
                value={form.username}
                onChange={(e) => setForm((prev) => ({ ...prev, username: e.target.value }))}
                fullWidth
                size="small"
                helperText={t('settings.calendarSync.credentialsOptional')}
              />
              <TextField
                label={t('settings.calendarSync.password')}
                type="password"
                value={form.password}
                onChange={(e) => setForm((prev) => ({ ...prev, password: e.target.value }))}
                fullWidth
                size="small"
                autoComplete="new-password"
                helperText={
                  editingId !== null && editingHasPassword
                    ? t('settings.calendarSync.passwordKeep')
                    : undefined
                }
              />
            </Box>
            <Box
              sx={{ display: 'grid', gap: 1.5, gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' } }}
            >
              <TextField
                label={t('settings.calendarSync.pastDays')}
                type="number"
                value={form.past_days}
                onChange={(e) => setForm((prev) => ({ ...prev, past_days: e.target.value }))}
                size="small"
                slotProps={{
                  htmlInput: { min: 0, max: 3650 },
                }}
              />
              <TextField
                label={t('settings.calendarSync.futureDays')}
                type="number"
                value={form.future_days}
                onChange={(e) => setForm((prev) => ({ ...prev, future_days: e.target.value }))}
                size="small"
                slotProps={{
                  htmlInput: { min: 0, max: 3650 },
                }}
              />
            </Box>
            <FormControlLabel
              control={
                <Switch
                  checked={form.sync_enabled}
                  onChange={(e) => setForm((prev) => ({ ...prev, sync_enabled: e.target.checked }))}
                />
              }
              label={t('settings.calendarSync.autoSync')}
            />
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={closeDialog} disabled={saving}>
            {t('common.cancel')}
          </Button>
          <Button
            variant="contained"
            onClick={() => void handleSave()}
            disabled={saving || !form.name.trim() || !form.url.trim()}
            startIcon={saving ? <CircularProgress size={16} color="inherit" /> : undefined}
          >
            {t('common.save')}
          </Button>
        </DialogActions>
      </Dialog>

      <Dialog open={deleteDialogOpen} onClose={() => setDeleteDialogOpen(false)}>
        <DialogTitle>{t('settings.calendarSync.deleteTitle')}</DialogTitle>
        <DialogContent>
          <DialogContentText>
            {t('settings.calendarSync.deleteConfirm', { name: calendarToDelete?.name })}
          </DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setDeleteDialogOpen(false)}>{t('common.cancel')}</Button>
          <Button
            color="error"
            variant="contained"
            onClick={(e) => {
              refocus(e.currentTarget);
              void handleDeleteConfirm();
            }}
            disabled={deleting}
          >
            {t('common.delete')}
          </Button>
        </DialogActions>
      </Dialog>
    </>
  );
}
