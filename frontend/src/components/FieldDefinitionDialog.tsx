import AddIcon from '@mui/icons-material/Add';
import DeleteIcon from '@mui/icons-material/Delete';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  IconButton,
  MenuItem,
  Stack,
  Switch,
  TextField,
  Typography,
} from '@mui/material';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  FIELD_TYPES,
  type FieldDefinition,
  type FieldDefinitionInput,
  type FieldDefinitionTarget,
  type FieldSensitivity,
  type FieldType,
} from '../api/fieldDefinitions';
import { useDirtyDialog } from '../hooks/useDirtyDialog';
import { useRowKeys } from '../hooks/useRowKeys';
import { localizeReason } from '../i18n/reason';
import { groupLength, MAX_GROUP_LENGTH } from '../utils/customFieldGroups';
import {
  type GuardedEditRefusal,
  parseGuardedEditRefusal,
  REASON_SHAPE_IMMUTABLE,
  suggestMigrationKey,
} from '../utils/customFieldMigration';
import { getErrorMessageOr } from '../utils/errorHandler';
import AppDialog from './AppDialog';

interface FieldDefinitionDialogProps {
  open: boolean;
  onClose: () => void;
  onSave: (input: FieldDefinitionInput) => Promise<void>;
  definition?: FieldDefinition | null; // null/undefined = create mode
  // Existing group labels offered as suggestions for the Group field.
  groupSuggestions?: string[];
  // Migration mode (ADR 0046 decision 2, #3376): defines the NEW definition a
  // breaking change migrates into. The form is seeded from `seed` (what the
  // refused edit asked for), the key must be new, the target is fixed, and
  // saving only hands the input to `onSave` -- nothing is written here.
  migration?: { from: FieldDefinition; seed: FieldDefinitionInput } | null;
  // Offered when an edit is refused by a guarded-edit rule. Receives the
  // attempted input so the migration starts from what the user wanted.
  onMigrate?: (attempted: FieldDefinitionInput) => void;
}

interface FormState {
  target: FieldDefinitionTarget;
  label: string;
  key: string;
  type: FieldType;
  multi: boolean;
  min: string;
  max: string;
  maxLength: string;
  pattern: string;
  enumValues: string[];
  projectionMode: 'internal' | 'vcard';
  vcardName: string;
  sensitivity: FieldSensitivity;
  group: string;
}

const emptyForm: FormState = {
  target: 'contact',
  label: '',
  key: '',
  type: 'string',
  multi: false,
  min: '',
  max: '',
  maxLength: '',
  pattern: '',
  enumValues: [],
  projectionMode: 'internal',
  vcardName: '',
  sensitivity: 'normal',
  group: '',
};

type FormFields = Pick<FieldDefinitionInput, 'label' | 'key' | 'type'> &
  Partial<
    Pick<FieldDefinitionInput, 'target' | 'constraints' | 'projection' | 'sensitivity' | 'group'>
  >;

// Seeds the form from a stored definition or from an input payload (both carry
// the same editable fields).
function formFromFields(source: FormFields): FormState {
  const constraints = source.constraints || {};
  const projection = source.projection || 'internal-only';
  return {
    target: source.target ?? 'contact',
    label: source.label,
    key: source.key,
    type: source.type,
    multi: !!constraints.multi,
    min: constraints.min != null ? String(constraints.min) : '',
    max: constraints.max != null ? String(constraints.max) : '',
    maxLength: constraints.maxLength != null ? String(constraints.maxLength) : '',
    pattern: constraints.pattern || '',
    enumValues: constraints.values ? [...constraints.values] : [],
    projectionMode: projection.startsWith('vcard:') ? 'vcard' : 'internal',
    vcardName: projection.replace(/^vcard:X-/, ''),
    sensitivity: source.sensitivity ?? 'normal',
    group: source.group ?? '',
  };
}

// FieldDefinitionDialog creates and edits a FieldDefinition (T7's replacement
// for v1's name-only editor). Key is read-only in edit mode: it is the stable
// machine name and the backend rejects changes to it on update.
export default function FieldDefinitionDialog({
  open,
  onClose,
  onSave,
  definition,
  groupSuggestions = [],
  migration = null,
  onMigrate,
}: FieldDefinitionDialogProps) {
  const { t } = useTranslation();
  const isEditing = !!definition;
  const [form, setForm] = useState<FormState>(emptyForm);
  const [error, setError] = useState('');
  const [saving, setSaving] = useState(false);
  // Set when the server refuses a guarded edit; drives the migrate offer.
  const [refusal, setRefusal] = useState<{
    detail: GuardedEditRefusal;
    attempted: FieldDefinitionInput;
  } | null>(null);
  const enumRowKeys = useRowKeys(form.enumValues.length);

  useEffect(() => {
    if (open) {
      if (migration) {
        setForm({
          ...formFromFields(migration.seed),
          target: migration.from.target ?? 'contact',
          key: suggestMigrationKey(migration.from.key),
        });
      } else if (definition) {
        setForm(formFromFields(definition));
      } else {
        setForm(emptyForm);
      }
      setError('');
      setRefusal(null);
    }
  }, [open, definition, migration]);

  const set = (patch: Partial<FormState>) => {
    markDirty();
    setForm((prev) => ({ ...prev, ...patch }));
  };

  const updateEnumRow = (index: number, next: string) => {
    set({ enumValues: form.enumValues.map((v, i) => (i === index ? next : v)) });
  };
  const removeEnumRow = (index: number) => {
    enumRowKeys.onRemove(index);
    set({ enumValues: form.enumValues.filter((_, i) => i !== index) });
  };
  const addEnumRow = () => {
    enumRowKeys.onAdd();
    set({ enumValues: [...form.enumValues, ''] });
  };

  const handleSave = async () => {
    if (!form.label.trim()) {
      setError(t('customFields.labelRequired'));
      return;
    }
    if (!isEditing && !form.key.trim()) {
      setError(t('customFields.keyRequired'));
      return;
    }
    if (form.type === 'enum' && form.enumValues.filter((v) => v.trim()).length === 0) {
      setError(t('customFields.enumValuesRequired'));
      return;
    }
    if (form.target === 'contact' && form.projectionMode === 'vcard' && !form.vcardName.trim()) {
      setError(t('customFields.vcardNameRequired'));
      return;
    }

    const group = form.group.trim();
    if (groupLength(group) > MAX_GROUP_LENGTH) {
      setError(t('customFields.groupTooLong', { max: MAX_GROUP_LENGTH }));
      return;
    }

    const constraints: Record<string, unknown> = {};
    if (form.multi) constraints.multi = true;
    if (form.type === 'number') {
      if (form.min !== '') constraints.min = Number(form.min);
      if (form.max !== '') constraints.max = Number(form.max);
    }
    if (form.type === 'string' || form.type === 'text') {
      if (form.maxLength !== '') constraints.maxLength = Number(form.maxLength);
      if (form.pattern.trim()) constraints.pattern = form.pattern.trim();
    }
    if (form.type === 'enum') {
      const values = form.enumValues.map((v) => v.trim()).filter(Boolean);
      if (values.length > 0) constraints.values = values;
    }

    const input: FieldDefinitionInput = {
      // The target is fixed at creation (the server rejects a change), and
      // `contact` is the default, so it is only sent for a new entity field.
      ...(!isEditing && form.target !== 'contact' ? { target: form.target } : {}),
      label: form.label.trim(),
      key: form.key.trim(),
      type: form.type,
      constraints:
        Object.keys(constraints).length > 0
          ? (constraints as FieldDefinitionInput['constraints'])
          : undefined,
      // Only a contact field can project into a vCard (ADR 0043 decision 5).
      projection:
        form.target === 'contact' && form.projectionMode === 'vcard'
          ? `vcard:X-${form.vcardName.trim()}`
          : 'internal-only',
      sensitivity: form.sensitivity,
      // Always sent: "" clears the group on update (omitting would keep it).
      group,
    };

    setSaving(true);
    setError('');
    setRefusal(null);
    try {
      await onSave(input);
      handleClose();
    } catch (err) {
      const detail = isEditing ? parseGuardedEditRefusal(err) : null;
      if (detail && onMigrate) {
        setRefusal({ detail, attempted: input });
      } else {
        setError(getErrorMessageOr(err, t('customFields.saveError')));
      }
    } finally {
      setSaving(false);
    }
  };

  const handleClose = () => {
    setForm(emptyForm);
    onClose();
  };
  const { markDirty, requestClose, guardElement } = useDirtyDialog(open, handleClose);

  return (
    <AppDialog open={open} onClose={requestClose} maxWidth="sm" fullWidth>
      <DialogTitle>
        {migration
          ? t('customFields.migrate.defineTitle')
          : isEditing
            ? t('customFields.editTitle')
            : t('customFields.addTitle')}
      </DialogTitle>
      <DialogContent>
        <Box sx={{ pt: 1, display: 'flex', flexDirection: 'column', gap: 2 }}>
          {migration && (
            <Alert severity="info">
              {t('customFields.migrate.defineHint', { name: migration.from.label })}
            </Alert>
          )}
          {error && (
            <Typography color="error" sx={{ fontSize: '0.875rem' }}>
              {error}
            </Typography>
          )}
          {refusal && (
            <Alert
              severity="warning"
              role="alert"
              action={
                <Button
                  color="inherit"
                  size="small"
                  sx={{ minHeight: 44 }}
                  onClick={() => {
                    const attempted = refusal.attempted;
                    handleClose();
                    onMigrate?.(attempted);
                  }}
                >
                  {t('customFields.migrate.action')}
                </Button>
              }
            >
              <Typography variant="body2" sx={{ fontWeight: 500 }}>
                {localizeReason(refusal.detail.reasonCode, { count: refusal.detail.count }) ??
                  t('customFields.saveError')}
              </Typography>
              {refusal.detail.reasonCode === REASON_SHAPE_IMMUTABLE && refusal.detail.count > 0 && (
                <Typography variant="body2">
                  {t('customFields.migrate.existingValues', { count: refusal.detail.count })}
                </Typography>
              )}
              <Typography variant="body2">{t('customFields.migrate.refusalHint')}</Typography>
              {refusal.detail.entityIds.length > 0 && (
                <Typography variant="body2" sx={{ wordBreak: 'break-all' }}>
                  {t('customFields.migrate.sampleIds', {
                    ids: refusal.detail.entityIds.join(', '),
                  })}
                </Typography>
              )}
            </Alert>
          )}

          <TextField
            select
            label={t('customFields.appliesTo')}
            value={form.target}
            onChange={(e) => set({ target: e.target.value as FieldDefinitionTarget })}
            disabled={isEditing || !!migration}
            fullWidth
          >
            <MenuItem value="contact">{t('customFields.targets.contact')}</MenuItem>
            <MenuItem value="organisation">{t('entities.kind.organisation')}</MenuItem>
            <MenuItem value="place">{t('entities.kind.place')}</MenuItem>
            <MenuItem value="pet">{t('entities.kind.pet')}</MenuItem>
          </TextField>

          <TextField
            label={t('customFields.label')}
            value={form.label}
            onChange={(e) => set({ label: e.target.value })}
            fullWidth
            required
            helperText={t('customFields.labelHint')}
          />
          <TextField
            label={t('customFields.key')}
            value={form.key}
            onChange={(e) => set({ key: e.target.value })}
            fullWidth
            required
            disabled={isEditing}
            helperText={t('customFields.keyHint')}
          />

          <TextField
            select
            label={t('customFields.type')}
            value={form.type}
            onChange={(e) => set({ type: e.target.value as FieldType })}
            fullWidth
          >
            {FIELD_TYPES.map((type) => (
              <MenuItem key={type} value={type}>
                {t(`customFields.types.${type}`)}
              </MenuItem>
            ))}
          </TextField>

          <FormControlLabel
            control={
              <Switch checked={form.multi} onChange={(e) => set({ multi: e.target.checked })} />
            }
            label={t('customFields.multi')}
          />

          {form.type === 'string' || form.type === 'text' ? (
            <Stack direction="row" spacing={2}>
              <TextField
                label={t('customFields.maxLength')}
                type="number"
                value={form.maxLength}
                onChange={(e) => set({ maxLength: e.target.value })}
                sx={{ width: 180 }}
              />
              <TextField
                label={t('customFields.pattern')}
                value={form.pattern}
                onChange={(e) => set({ pattern: e.target.value })}
                fullWidth
                helperText={t('customFields.patternHint')}
              />
            </Stack>
          ) : form.type === 'number' ? (
            <Stack direction="row" spacing={2}>
              <TextField
                label={t('customFields.min')}
                type="number"
                value={form.min}
                onChange={(e) => set({ min: e.target.value })}
              />
              <TextField
                label={t('customFields.max')}
                type="number"
                value={form.max}
                onChange={(e) => set({ max: e.target.value })}
              />
            </Stack>
          ) : form.type === 'enum' ? (
            <Box>
              <Typography variant="subtitle2" gutterBottom>
                {t('customFields.enumValues')}
              </Typography>
              <Stack spacing={1}>
                {form.enumValues.map((value, index) => (
                  <Stack
                    key={enumRowKeys.keyAt(index)}
                    direction="row"
                    spacing={1}
                    sx={{
                      alignItems: 'center',
                    }}
                  >
                    <TextField
                      size="small"
                      fullWidth
                      value={value}
                      onChange={(e) => updateEnumRow(index, e.target.value)}
                    />
                    <IconButton
                      size="small"
                      color="error"
                      onClick={() => removeEnumRow(index)}
                      aria-label={t('common.deleteEntry', { number: index + 1 })}
                    >
                      <DeleteIcon fontSize="small" />
                    </IconButton>
                  </Stack>
                ))}
                <Box>
                  <Button
                    size="small"
                    startIcon={<AddIcon />}
                    onClick={addEnumRow}
                    variant="outlined"
                  >
                    {t('common.add')}
                  </Button>
                </Box>
              </Stack>
            </Box>
          ) : null}

          {form.target === 'contact' && (
            <TextField
              select
              label={t('customFields.projection')}
              value={form.projectionMode}
              onChange={(e) =>
                set({ projectionMode: e.target.value as FormState['projectionMode'] })
              }
              fullWidth
            >
              <MenuItem value="internal">{t('customFields.projectionInternal')}</MenuItem>
              <MenuItem value="vcard">{t('customFields.projectionVcard')}</MenuItem>
            </TextField>
          )}
          {form.target === 'contact' && form.projectionMode === 'vcard' && (
            <TextField
              label={t('customFields.vcardName')}
              value={form.vcardName}
              onChange={(e) => set({ vcardName: e.target.value })}
              fullWidth
              required
              helperText={t('customFields.vcardNameHint')}
            />
          )}

          <Autocomplete
            freeSolo
            options={groupSuggestions}
            inputValue={form.group}
            onInputChange={(_, value) => set({ group: value })}
            renderInput={(params) => (
              <TextField
                {...params}
                label={t('customFields.group')}
                helperText={t('customFields.groupHint', { max: MAX_GROUP_LENGTH })}
              />
            )}
          />

          <TextField
            select
            label={t('customFields.sensitivity')}
            value={form.sensitivity}
            onChange={(e) => set({ sensitivity: e.target.value as FieldSensitivity })}
            fullWidth
          >
            <MenuItem value="normal">{t('customFields.sensitivityNormal')}</MenuItem>
            <MenuItem value="private">{t('customFields.sensitivityPrivate')}</MenuItem>
            <MenuItem value="secret">{t('customFields.sensitivitySecret')}</MenuItem>
          </TextField>
        </Box>
      </DialogContent>
      <DialogActions>
        <Button onClick={requestClose} disabled={saving}>
          {t('common.cancel')}
        </Button>
        <Button onClick={() => void handleSave()} variant="contained" disabled={saving}>
          {saving
            ? t('common.saving')
            : migration
              ? t('customFields.migrate.continue')
              : t('common.save')}
        </Button>
      </DialogActions>
      {guardElement}
    </AppDialog>
  );
}
