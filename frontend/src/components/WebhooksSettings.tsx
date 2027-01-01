import AddIcon from '@mui/icons-material/Add';
import ContentCopyIcon from '@mui/icons-material/ContentCopy';
import DeleteIcon from '@mui/icons-material/Delete';
import EditIcon from '@mui/icons-material/Edit';
import ExpandLessIcon from '@mui/icons-material/ExpandLess';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import PlayArrowIcon from '@mui/icons-material/PlayArrow';
import WebhookIcon from '@mui/icons-material/Webhook';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  Collapse,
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
  createWebhook,
  deleteWebhook,
  getWebhookDeliveries,
  getWebhooks,
  testWebhook,
  updateWebhook,
  type Webhook,
  type WebhookCreateResponse,
  type WebhookDelivery,
} from '../api/webhooks';
import { useSnackbar } from '../context/SnackbarContext';
import { useRefocusAfterFailure } from '../hooks/useRefocusAfterFailure';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { copyToClipboard } from '../utils/clipboard';
import { getErrorMessageOr } from '../utils/errorHandler';
import LoadError from './LoadError';

const SUPPORTED_EVENTS = [
  'contact.created',
  'contact.updated',
  'contact.deleted',
  // Issue #2002: fired when a contact is restored from the trash.
  'contact.restored',
  'note.created',
  'note.updated',
  'note.deleted',
  'activity.created',
  'activity.updated',
  'activity.deleted',
  'reminder.triggered',
  'birthday.occurred',
  // Issue #177: event-driven reach-out suggestions (org/title/address change).
  'reach_out_suggested',
  // Issue #273/#275: scheduled DB integrity check / restore drill failures.
  'db.integrity_check_failed',
  'db.restore_drill_failed',
  // Issue #428: alerting on subsystem failure/recovery transitions. One pair,
  // with the specific condition carried in the payload.
  'alert.raised',
  'alert.cleared',
];
// This list mirrors the backend `oneof` in models/dtos.go's WebhookInput and
// must stay in sync with it (frontend trap 4).

interface WebhookFormState {
  name: string;
  url: string;
  events: string[];
  is_active: boolean;
  // null = follow the server default; true/false = an explicit choice.
  include_sensitive: boolean | null;
}

const emptyForm = (): WebhookFormState => ({
  name: '',
  url: '',
  events: [],
  is_active: true,
  // New webhooks follow the server default until the user touches the switch.
  include_sensitive: null,
});

export default function WebhooksSettings() {
  const { t } = useTranslation();
  const { showError } = useSnackbar();
  const [webhooks, setWebhooks] = useState<Webhook[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  // The list-load failure is its own state (not `error`, which is the dismissible
  // mutation banner): it replaces the list and its empty copy, with a Retry.
  const [loadError, setLoadError] = useState('');
  const [success, setSuccess] = useState('');

  const [dialogOpen, setDialogOpen] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [form, setForm] = useState<WebhookFormState>(emptyForm());
  const [saving, setSaving] = useState(false);
  const [dialogError, setDialogError] = useState('');

  const [deleteDialogOpen, setDeleteDialogOpen] = useState(false);
  const [webhookToDelete, setWebhookToDelete] = useState<Webhook | null>(null);
  const [deleting, setDeleting] = useState(false);

  const [expandedDeliveries, setExpandedDeliveries] = useState<Record<number, boolean>>({});
  const [deliveries, setDeliveries] = useState<Record<number, WebhookDelivery[]>>({});
  const [loadingDeliveries, setLoadingDeliveries] = useState<Record<number, boolean>>({});

  const [testing, setTesting] = useState<Record<number, boolean>>({});

  const [createdWebhook, setCreatedWebhook] = useState<WebhookCreateResponse | null>(null);
  const [secretCopied, setSecretCopied] = useState(false);

  const loadWebhooks = useCallback(async () => {
    try {
      setLoading(true);
      setLoadError('');
      const data = await getWebhooks();
      setWebhooks(data);
    } catch (err) {
      setLoadError(getErrorMessageOr(err, t('settings.webhooks.loadError')));
    } finally {
      setLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void loadWebhooks();
  }, [loadWebhooks]);

  const openCreate = () => {
    setEditingId(null);
    setForm(emptyForm());
    setDialogError('');
    setDialogOpen(true);
  };

  const openEdit = (wh: Webhook) => {
    setEditingId(wh.id);
    setForm({
      name: wh.name,
      url: wh.url,
      events: wh.events,
      is_active: wh.is_active,
      include_sensitive: wh.include_sensitive ?? null,
    });
    setDialogError('');
    setDialogOpen(true);
  };

  const resetDialog = () => {
    setDialogError('');
    setDialogOpen(false);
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
    try {
      if (editingId !== null) {
        const updated = await updateWebhook(editingId, form);
        setWebhooks((prev) => prev.map((w) => (w.id === editingId ? updated : w)));
        resetDialog();
      } else {
        const created = await createWebhook(form);
        setWebhooks((prev) => [created, ...prev]);
        resetDialog();
        setCreatedWebhook(created);
        setSecretCopied(false);
      }
    } catch (err) {
      setDialogError(getErrorMessageOr(err, t('settings.webhooks.saveError')));
    } finally {
      setSaving(false);
    }
  };

  const handleCopySecret = async () => {
    if (!createdWebhook) return;
    if (!(await copyToClipboard(createdWebhook.secret))) {
      setSecretCopied(false);
      showError(t('common.copyFailed'));
      return;
    }
    setSecretCopied(true);
    setTimeout(() => setSecretCopied(false), 2000);
  };

  const refocus = useRefocusAfterFailure(`${Object.values(testing).join()}:${deleting}`);

  const handleDeleteClick = (wh: Webhook) => {
    setWebhookToDelete(wh);
    setDeleteDialogOpen(true);
  };

  const handleDeleteConfirm = async () => {
    if (!webhookToDelete) return;
    setDeleting(true);
    try {
      await deleteWebhook(webhookToDelete.id);
      setWebhooks((prev) => prev.filter((w) => w.id !== webhookToDelete.id));
      setDeleteDialogOpen(false);
      setWebhookToDelete(null);
    } catch (err) {
      setError(getErrorMessageOr(err, t('settings.webhooks.deleteError')));
      setDeleteDialogOpen(false);
    } finally {
      setDeleting(false);
    }
  };

  const handleTest = async (wh: Webhook) => {
    setTesting((prev) => ({ ...prev, [wh.id]: true }));
    setSuccess('');
    setError('');
    try {
      const result = await testWebhook(wh.id);
      const d = result.delivery;
      if (d.status_code && d.status_code >= 200 && d.status_code < 300) {
        setSuccess(t('settings.webhooks.testSuccess', { statusCode: d.status_code }));
      } else {
        // #2920: the server's own error text when it sent one, else a line in
        // the UI language (never a hand-built English `status …`).
        setError(
          d.error
            ? t('settings.webhooks.testFailed', { error: d.error })
            : d.status_code
              ? t('settings.webhooks.testFailedStatus', { statusCode: d.status_code })
              : t('settings.webhooks.testFailedNoResponse'),
        );
      }
      // Prepend the new delivery into the cached list so it shows immediately
      setDeliveries((prev) => ({ ...prev, [wh.id]: [d, ...(prev[wh.id] || [])] }));
      // Auto-expand deliveries so the user can see the result
      setExpandedDeliveries((prev) => ({ ...prev, [wh.id]: true }));
    } catch (err) {
      setError(getErrorMessageOr(err, t('settings.webhooks.testFailed', { error: 'unknown' })));
    } finally {
      setTesting((prev) => ({ ...prev, [wh.id]: false }));
    }
  };

  const toggleDeliveries = async (wh: Webhook) => {
    const isOpen = expandedDeliveries[wh.id];
    setExpandedDeliveries((prev) => ({ ...prev, [wh.id]: !isOpen }));
    if (!isOpen && !deliveries[wh.id]) {
      setLoadingDeliveries((prev) => ({ ...prev, [wh.id]: true }));
      try {
        const data = await getWebhookDeliveries(wh.id);
        setDeliveries((prev) => ({ ...prev, [wh.id]: data }));
      } catch {
        // silently fail
      } finally {
        setLoadingDeliveries((prev) => ({ ...prev, [wh.id]: false }));
      }
    }
  };

  const getEventLabel = (event: string) => {
    return t(`settings.webhooks.eventLabels.${event}`, { defaultValue: event });
  };

  return (
    <>
      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box
            sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mb: 1 }}
          >
            <Box sx={{ display: 'flex', alignItems: 'center' }}>
              <WebhookIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
              <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
                {t('settings.webhooks.title')}
              </Typography>
            </Box>
            <Button
              variant="contained"
              color="primary"
              size="small"
              startIcon={<AddIcon />}
              onClick={openCreate}
            >
              {t('settings.webhooks.add')}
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
              {t('settings.webhooks.description')}
            </Typography>

            {loadError && <LoadError message={loadError} onRetry={() => void loadWebhooks()} />}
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
            {webhooks.some((wh) => (wh.include_sensitive ?? null) === null) && (
              <Alert severity="info" sx={{ py: 0 }}>
                {t('settings.webhooks.defaultNotice')}
              </Alert>
            )}

            {loading ? (
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('settings.webhooks.loading')}
              </Typography>
            ) : webhooks.length === 0 && loadError ? null : webhooks.length === 0 ? (
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                  fontStyle: 'italic',
                }}
              >
                {t('settings.webhooks.noWebhooks')}
              </Typography>
            ) : (
              <List dense sx={{ py: 0 }}>
                {webhooks.map((wh) => (
                  <Box key={wh.id}>
                    <ListItem
                      sx={{ px: 0 }}
                      secondaryAction={
                        <Box sx={{ display: 'flex', gap: 0.5 }}>
                          <IconButton
                            size="small"
                            onClick={(e) => {
                              refocus(e.currentTarget);
                              void handleTest(wh);
                            }}
                            disabled={testing[wh.id]}
                            title={t('settings.webhooks.test')}
                            aria-label={t('settings.webhooks.testNamed', { name: wh.name })}
                          >
                            <PlayArrowIcon fontSize="small" />
                          </IconButton>
                          <IconButton
                            size="small"
                            onClick={() => openEdit(wh)}
                            title={t('settings.webhooks.edit')}
                            aria-label={t('common.editNamed', { name: wh.name })}
                          >
                            <EditIcon fontSize="small" />
                          </IconButton>
                          <IconButton
                            size="small"
                            onClick={() => handleDeleteClick(wh)}
                            color="error"
                            title={t('settings.webhooks.delete')}
                            aria-label={t('common.deleteNamed', { name: wh.name })}
                          >
                            <DeleteIcon fontSize="small" />
                          </IconButton>
                        </Box>
                      }
                    >
                      <ListItemText
                        primary={
                          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                            <Typography variant="body2" sx={{ fontWeight: 500 }}>
                              {wh.name}
                            </Typography>
                            <Chip
                              size="small"
                              label={
                                wh.is_active
                                  ? t('settings.webhooks.active')
                                  : t('settings.webhooks.inactive')
                              }
                              color={wh.is_active ? 'success' : 'default'}
                              sx={{ height: 18, fontSize: '0.7rem' }}
                            />
                            {wh.delivery_health?.failed_permanently && (
                              <Tooltip title={t('settings.webhooks.deliveryFailingPermanently')}>
                                <Chip
                                  size="small"
                                  color="error"
                                  label={t('settings.webhooks.willNotRetry')}
                                  sx={{ height: 18, fontSize: '0.7rem' }}
                                />
                              </Tooltip>
                            )}
                          </Box>
                        }
                        secondary={
                          <Box>
                            <Typography
                              variant="caption"
                              sx={{
                                color: 'text.secondary',
                                display: 'block',
                              }}
                            >
                              {wh.url.length > 60 ? `${wh.url.slice(0, 57)}...` : wh.url}
                            </Typography>
                            <Typography
                              variant="caption"
                              sx={{
                                color: 'text.secondary',
                              }}
                            >
                              {wh.events.length} {t('settings.webhooks.eventsCount')}
                            </Typography>
                          </Box>
                        }
                        slotProps={{
                          primary: { component: 'div' },
                          secondary: { component: 'div' },
                        }}
                      />
                    </ListItem>

                    <Box sx={{ pl: 2, pb: 1 }}>
                      <Button
                        size="small"
                        onClick={() => void toggleDeliveries(wh)}
                        endIcon={
                          expandedDeliveries[wh.id] ? (
                            <ExpandLessIcon fontSize="small" />
                          ) : (
                            <ExpandMoreIcon fontSize="small" />
                          )
                        }
                        sx={{
                          fontSize: '0.75rem',
                          color: 'text.secondary',
                          textTransform: 'none',
                          p: 0,
                        }}
                      >
                        {t('settings.webhooks.deliveries')}
                      </Button>
                      <Collapse in={expandedDeliveries[wh.id]}>
                        <Box sx={{ mt: 0.5 }}>
                          {loadingDeliveries[wh.id] ? (
                            <Typography
                              variant="caption"
                              sx={{
                                color: 'text.secondary',
                              }}
                            >
                              {t('settings.webhooks.loadingDeliveries')}
                            </Typography>
                          ) : (deliveries[wh.id] || []).length === 0 ? (
                            <Typography
                              variant="caption"
                              sx={{
                                color: 'text.secondary',
                              }}
                            >
                              {t('settings.webhooks.noDeliveries')}
                            </Typography>
                          ) : (
                            (deliveries[wh.id] || []).slice(0, 5).map((d) => (
                              <Box
                                key={d.id}
                                sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 0.5 }}
                              >
                                <Chip
                                  size="small"
                                  label={d.status_code ?? t('settings.webhooks.deliveryErrorChip')}
                                  color={d.status_code && d.status_code < 300 ? 'success' : 'error'}
                                  sx={{ height: 18, fontSize: '0.7rem', minWidth: 36 }}
                                />
                                <Typography
                                  variant="caption"
                                  sx={{
                                    color: 'text.secondary',
                                  }}
                                >
                                  {d.event_type}
                                </Typography>
                                <Typography
                                  variant="caption"
                                  sx={{
                                    color: 'text.secondary',
                                  }}
                                >
                                  {formatLocalDateTime(new Date(d.created_at))}
                                </Typography>
                                {d.failed_permanently && (
                                  <Chip
                                    size="small"
                                    color="error"
                                    variant="outlined"
                                    label={t('settings.webhooks.willNotRetry')}
                                    sx={{ height: 18, fontSize: '0.65rem' }}
                                  />
                                )}
                                {d.error && (
                                  <Typography
                                    variant="caption"
                                    sx={{
                                      color: 'error.main',
                                      ml: 0.5,
                                    }}
                                  >
                                    {d.error}
                                  </Typography>
                                )}
                              </Box>
                            ))
                          )}
                        </Box>
                      </Collapse>
                    </Box>
                  </Box>
                ))}
              </List>
            )}
          </Stack>
        </CardContent>
      </Card>

      {/* Add/Edit dialog */}
      <Dialog open={dialogOpen} onClose={closeDialog} maxWidth="sm" fullWidth>
        <DialogTitle>
          {editingId !== null ? t('settings.webhooks.editTitle') : t('settings.webhooks.addTitle')}
        </DialogTitle>
        <DialogContent>
          <Stack spacing={2} sx={{ mt: 1 }}>
            {dialogError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {dialogError}
              </Alert>
            )}
            <TextField
              label={t('settings.webhooks.name')}
              value={form.name}
              onChange={(e) => setForm((f) => ({ ...f, name: e.target.value }))}
              size="small"
              required
              fullWidth
            />
            <TextField
              label={t('settings.webhooks.url')}
              value={form.url}
              onChange={(e) => setForm((f) => ({ ...f, url: e.target.value }))}
              size="small"
              required
              fullWidth
              placeholder="https://example.com/webhook"
            />
            <Autocomplete
              multiple
              options={SUPPORTED_EVENTS}
              value={form.events}
              onChange={(_, value) => setForm((f) => ({ ...f, events: value }))}
              getOptionLabel={getEventLabel}
              renderInput={(params) => (
                <TextField
                  {...params}
                  label={t('settings.webhooks.events')}
                  size="small"
                  required
                />
              )}
              renderValue={(value, getItemProps) =>
                value.map((option, index) => (
                  <Chip
                    {...getItemProps({ index })}
                    key={option}
                    label={getEventLabel(option)}
                    size="small"
                  />
                ))
              }
            />
            <FormControlLabel
              control={
                <Switch
                  checked={form.is_active}
                  onChange={(e) => setForm((f) => ({ ...f, is_active: e.target.checked }))}
                  size="small"
                />
              }
              label={t('settings.webhooks.active')}
            />
            <FormControlLabel
              control={
                <Switch
                  checked={form.include_sensitive ?? true}
                  onChange={(e) => setForm((f) => ({ ...f, include_sensitive: e.target.checked }))}
                  size="small"
                />
              }
              label={t('settings.webhooks.includeSensitive')}
            />
            <Typography variant="caption" color="text.secondary" sx={{ display: 'block', mt: -1 }}>
              {form.include_sensitive === null
                ? t('settings.webhooks.includeSensitiveDefaultNote')
                : t('settings.webhooks.includeSensitiveHelp')}
            </Typography>
            {form.include_sensitive === null && (
              <Button
                size="small"
                sx={{ alignSelf: 'flex-start' }}
                onClick={() => setForm((f) => ({ ...f, include_sensitive: true }))}
              >
                {t('settings.webhooks.keepFullData')}
              </Button>
            )}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button onClick={closeDialog} disabled={saving}>
            {t('settings.webhooks.cancel')}
          </Button>
          <Button
            onClick={() => void handleSave()}
            variant="contained"
            disabled={saving || !form.name.trim() || !form.url.trim() || form.events.length === 0}
          >
            {saving ? t('settings.webhooks.saving') : t('settings.webhooks.save')}
          </Button>
        </DialogActions>
      </Dialog>

      {/* Secret revealed dialog — shown once after creation */}
      <Dialog
        open={!!createdWebhook}
        onClose={() => setCreatedWebhook(null)}
        maxWidth="sm"
        fullWidth
      >
        <DialogTitle>{t('settings.webhooks.secretDialog.title')}</DialogTitle>
        <DialogContent>
          <Alert severity="warning" sx={{ mb: 2 }}>
            {t('apiTokens.createdDialog.warning')}
          </Alert>
          <Stack
            direction="row"
            spacing={1}
            sx={{
              alignItems: 'center',
            }}
          >
            <TextField
              value={createdWebhook?.secret || ''}
              fullWidth
              size="small"
              slotProps={{
                input: { readOnly: true },
                htmlInput: { style: { fontFamily: 'monospace', fontSize: '0.85rem' } },
              }}
            />
            <Tooltip
              title={
                secretCopied
                  ? t('apiTokens.createdDialog.copied')
                  : t('apiTokens.createdDialog.copy')
              }
            >
              <IconButton
                onClick={() => void handleCopySecret()}
                color={secretCopied ? 'success' : 'default'}
                aria-label={
                  secretCopied
                    ? t('apiTokens.createdDialog.copied')
                    : t('apiTokens.createdDialog.copy')
                }
              >
                <ContentCopyIcon />
              </IconButton>
            </Tooltip>
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button variant="contained" onClick={() => setCreatedWebhook(null)}>
            {t('apiTokens.createdDialog.done')}
          </Button>
        </DialogActions>
      </Dialog>

      {/* Delete confirmation dialog */}
      <Dialog open={deleteDialogOpen} onClose={() => setDeleteDialogOpen(false)}>
        <DialogTitle>{t('settings.webhooks.deleteDialog.title')}</DialogTitle>
        <DialogContent>
          <DialogContentText>
            {t('settings.webhooks.deleteDialog.message', { name: webhookToDelete?.name ?? '' })}
          </DialogContentText>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setDeleteDialogOpen(false)}>
            {t('settings.webhooks.deleteDialog.cancel')}
          </Button>
          <Button
            onClick={(e) => {
              refocus(e.currentTarget);
              void handleDeleteConfirm();
            }}
            color="error"
            disabled={deleting}
            autoFocus
          >
            {t('settings.webhooks.deleteDialog.confirm')}
          </Button>
        </DialogActions>
      </Dialog>
    </>
  );
}
