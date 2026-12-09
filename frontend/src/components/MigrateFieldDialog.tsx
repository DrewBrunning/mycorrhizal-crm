import AddIcon from '@mui/icons-material/Add';
import DeleteIcon from '@mui/icons-material/Delete';
import {
  Alert,
  Box,
  Button,
  Checkbox,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  IconButton,
  Stack,
  TextField,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  type FieldDefinition,
  type FieldDefinitionInput,
  type FieldDefinitionMigrationPreview,
  type FieldDefinitionMigrationResult,
  migrateFieldDefinitionValues,
  previewFieldDefinitionMigration,
} from '../api/fieldDefinitions';
import { buildMigrationMapping, type MappingRow } from '../utils/customFieldMigration';
import { getErrorMessageOr } from '../utils/errorHandler';
import AppDialog from './AppDialog';

interface MigrateFieldDialogProps {
  // The OLD definition whose values are migrated; null keeps the dialog closed.
  from: FieldDefinition | null;
  // The NEW definition to create (from the define step).
  newDefinition: FieldDefinitionInput | null;
  // Cancel/Close. Nothing has been written unless `onApplied` already fired.
  onClose: () => void;
  // Fired once the server applied the migration (new definition + values).
  onApplied: (result: FieldDefinitionMigrationResult) => void;
  // After apply: retire the old field (reuses the Settings retire flow).
  onRetireOld: (old: FieldDefinition) => void;
}

// Review/confirm/apply step of the breaking-change migration (ADR 0046
// decision 2). The preview is a read-only POST; only the explicit Apply click
// (behind a confirmation checkbox) writes, in one server transaction. Cancel at
// any point before Apply writes nothing. The dialog never shows stored values:
// only counts, reason buckets and bounded entity ids.
export default function MigrateFieldDialog({
  from,
  newDefinition,
  onClose,
  onApplied,
  onRetireOld,
}: MigrateFieldDialogProps) {
  const { t } = useTranslation();
  // Read inside the start-of-migration effect without restarting it on a language change.
  const tRef = useRef(t);
  tRef.current = t;
  const [rows, setRows] = useState<MappingRow[]>([]);
  const nextRowId = useRef(0);
  const [preview, setPreview] = useState<FieldDefinitionMigrationPreview | null>(null);
  // JSON of the mapping the shown preview was computed for; Apply is only
  // allowed when it equals the current mapping, so the user never confirms
  // numbers that belong to a different mapping.
  const [previewedFor, setPreviewedFor] = useState<string | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [applying, setApplying] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<FieldDefinitionMigrationResult | null>(null);

  const open = !!from && !!newDefinition;
  const mapping = newDefinition ? buildMigrationMapping(rows, newDefinition) : {};
  const mappingKey = JSON.stringify(mapping);
  const previewCurrent = preview !== null && previewedFor === mappingKey;

  const runPreview = useCallback(async () => {
    if (!from || !newDefinition) return;
    const body = {
      new_definition: newDefinition,
      mapping: buildMigrationMapping(rows, newDefinition),
    };
    setPreviewing(true);
    setError('');
    setConfirmed(false);
    try {
      setPreview(await previewFieldDefinitionMigration(from.id, body));
      setPreviewedFor(JSON.stringify(body.mapping));
    } catch (err) {
      setPreview(null);
      setPreviewedFor(null);
      setError(getErrorMessageOr(err, t('customFields.migrate.previewError')));
    } finally {
      setPreviewing(false);
    }
  }, [from, newDefinition, rows, t]);

  // Reset and run the first (identity-mapping) preview whenever a migration
  // starts. The preview is read-only, so opening the dialog writes nothing.
  useEffect(() => {
    setRows([]);
    setPreview(null);
    setPreviewedFor(null);
    setConfirmed(false);
    setResult(null);
    setError('');
    if (from && newDefinition) {
      void (async () => {
        setPreviewing(true);
        try {
          const first = await previewFieldDefinitionMigration(from.id, {
            new_definition: newDefinition,
            mapping: {},
          });
          setPreview(first);
          setPreviewedFor(JSON.stringify({}));
        } catch (err) {
          setError(getErrorMessageOr(err, tRef.current('customFields.migrate.previewError')));
        } finally {
          setPreviewing(false);
        }
      })();
    }
  }, [from, newDefinition]);

  const updateRow = (id: number, patch: Partial<MappingRow>) =>
    setRows((prev) => prev.map((r) => (r.id === id ? { ...r, ...patch } : r)));

  const apply = async () => {
    if (!from || !newDefinition) return;
    setApplying(true);
    setError('');
    try {
      const applied = await migrateFieldDefinitionValues(from.id, {
        new_definition: newDefinition,
        mapping,
      });
      setResult(applied);
      onApplied(applied);
    } catch (err) {
      // The server applies atomically: on failure nothing was written.
      setError(getErrorMessageOr(err, t('customFields.migrate.applyError')));
    } finally {
      setApplying(false);
    }
  };

  const busy = previewing || applying;
  // Only server-defined reason codes are translated; an unknown (newer) code
  // is shown raw rather than hidden.
  const reasonLabel = (reason: string) => {
    if (reason === 'invalid_value') return t('customFields.migrate.dropReasons.invalid_value');
    if (reason === 'multiple_values') return t('customFields.migrate.dropReasons.multiple_values');
    return reason;
  };

  return (
    <AppDialog
      open={open}
      onClose={busy ? undefined : onClose}
      maxWidth="sm"
      fullWidth
      aria-labelledby="migrate-field-title"
    >
      <DialogTitle id="migrate-field-title">
        {result ? t('customFields.migrate.doneTitle') : t('customFields.migrate.reviewTitle')}
      </DialogTitle>
      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          {error && (
            <Alert severity="error" role="alert">
              {error}
            </Alert>
          )}

          {result ? (
            <>
              <Alert severity="success" role="status">
                {t('customFields.migrate.appliedSummary', {
                  migrated: result.migrated,
                  dropped: result.dropped,
                  name: result.new_definition.label,
                })}
              </Alert>
              <Typography variant="body2">
                {t('customFields.migrate.retireOfferBody', { name: from?.label ?? '' })}
              </Typography>
            </>
          ) : (
            <>
              <Typography variant="body2">
                {t('customFields.migrate.reviewIntro', {
                  from: from?.label ?? '',
                  to: newDefinition?.label ?? '',
                })}
              </Typography>

              <Box component="section" aria-labelledby="migrate-mapping-heading">
                <Typography
                  id="migrate-mapping-heading"
                  variant="subtitle2"
                  component="h3"
                  gutterBottom
                >
                  {t('customFields.migrate.mappingTitle')}
                </Typography>
                <Typography variant="body2" sx={{ color: 'text.secondary', mb: 1 }}>
                  {t('customFields.migrate.mappingHint')}
                </Typography>
                <Stack spacing={1}>
                  {rows.map((row, index) => (
                    <Stack key={row.id} direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                      <TextField
                        size="small"
                        fullWidth
                        label={t('customFields.migrate.oldValue')}
                        value={row.from}
                        onChange={(e) => updateRow(row.id, { from: e.target.value })}
                      />
                      <TextField
                        size="small"
                        fullWidth
                        label={t('customFields.migrate.newValue')}
                        value={row.to}
                        onChange={(e) => updateRow(row.id, { to: e.target.value })}
                      />
                      <IconButton
                        color="error"
                        onClick={() => setRows((prev) => prev.filter((r) => r.id !== row.id))}
                        aria-label={t('customFields.migrate.removeMapping', { number: index + 1 })}
                        sx={{ minWidth: 44, minHeight: 44 }}
                      >
                        <DeleteIcon fontSize="small" />
                      </IconButton>
                    </Stack>
                  ))}
                  <Box>
                    <Button
                      size="small"
                      variant="outlined"
                      startIcon={<AddIcon />}
                      sx={{ minHeight: 44 }}
                      onClick={() =>
                        setRows((prev) => [...prev, { id: nextRowId.current++, from: '', to: '' }])
                      }
                    >
                      {t('customFields.migrate.addMapping')}
                    </Button>
                  </Box>
                </Stack>
              </Box>

              <Box component="section" aria-labelledby="migrate-preview-heading">
                <Stack direction="row" spacing={1} sx={{ alignItems: 'center', mb: 1 }}>
                  <Typography
                    id="migrate-preview-heading"
                    variant="subtitle2"
                    component="h3"
                    sx={{ flex: 1 }}
                  >
                    {t('customFields.migrate.previewTitle')}
                  </Typography>
                  <Button
                    size="small"
                    onClick={() => void runPreview()}
                    disabled={busy}
                    sx={{ minHeight: 44 }}
                  >
                    {t('customFields.migrate.refreshPreview')}
                  </Button>
                </Stack>
                <div aria-live="polite">
                  {previewing && (
                    <Box sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
                      <CircularProgress size={16} />
                      <Typography variant="body2">
                        {t('customFields.migrate.previewing')}
                      </Typography>
                    </Box>
                  )}
                  {preview && !previewing && (
                    <Stack spacing={0.5}>
                      <Typography variant="body2">
                        {t('customFields.migrate.previewCounts', {
                          total: preview.total_values,
                          migrated: preview.migrated,
                          dropped: preview.dropped,
                        })}
                      </Typography>
                      {!previewCurrent && (
                        <Alert severity="info">{t('customFields.migrate.previewStale')}</Alert>
                      )}
                      {Object.entries(preview.drop_reasons ?? {}).map(([reason, count]) => (
                        <Typography key={reason} variant="body2" sx={{ color: 'warning.main' }}>
                          {t('customFields.migrate.dropReasonLine', {
                            reason: reasonLabel(reason),
                            count,
                          })}
                        </Typography>
                      ))}
                      {preview.sample_dropped_entity_ids.length > 0 && (
                        <Typography variant="body2" sx={{ wordBreak: 'break-all' }}>
                          {t('customFields.migrate.droppedExamples', {
                            ids: preview.sample_dropped_entity_ids.join(', '),
                          })}
                        </Typography>
                      )}
                      {preview.sample_migrated_entity_ids.length > 0 && (
                        <Typography variant="body2" sx={{ wordBreak: 'break-all' }}>
                          {t('customFields.migrate.migratedExamples', {
                            ids: preview.sample_migrated_entity_ids.join(', '),
                          })}
                        </Typography>
                      )}
                    </Stack>
                  )}
                </div>
              </Box>

              <FormControlLabel
                control={
                  <Checkbox
                    checked={confirmed}
                    onChange={(e) => setConfirmed(e.target.checked)}
                    disabled={!previewCurrent || busy}
                  />
                }
                label={t('customFields.migrate.confirm', {
                  migrated: preview?.migrated ?? 0,
                  dropped: preview?.dropped ?? 0,
                })}
              />
            </>
          )}
        </Stack>
      </DialogContent>
      <DialogActions>
        {result ? (
          <>
            <Button onClick={onClose} sx={{ minHeight: 44 }}>
              {t('customFields.migrate.keepOld')}
            </Button>
            <Button
              variant="contained"
              color="warning"
              onClick={() => from && onRetireOld(from)}
              sx={{ minHeight: 44 }}
            >
              {t('customFields.migrate.retireOld')}
            </Button>
          </>
        ) : (
          <>
            <Button onClick={onClose} disabled={busy} sx={{ minHeight: 44 }}>
              {t('common.cancel')}
            </Button>
            <Button
              variant="contained"
              onClick={() => void apply()}
              disabled={busy || !previewCurrent || !confirmed}
              sx={{ minHeight: 44 }}
            >
              {applying ? t('customFields.migrate.applying') : t('customFields.migrate.apply')}
            </Button>
          </>
        )}
      </DialogActions>
    </AppDialog>
  );
}
