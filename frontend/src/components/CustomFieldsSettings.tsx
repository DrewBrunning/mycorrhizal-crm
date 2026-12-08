import AddIcon from '@mui/icons-material/Add';
import ArchiveIcon from '@mui/icons-material/Archive';
import ArrowDownwardIcon from '@mui/icons-material/ArrowDownward';
import ArrowUpwardIcon from '@mui/icons-material/ArrowUpward';
import EditIcon from '@mui/icons-material/Edit';
import TuneIcon from '@mui/icons-material/Tune';
import {
  Box,
  Button,
  Card,
  CardContent,
  Chip,
  Divider,
  IconButton,
  List,
  ListItem,
  ListItemText,
  Stack,
  Typography,
} from '@mui/material';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type {
  FieldDefinition,
  FieldDefinitionInput,
  FieldDefinitionMigrationResult,
} from '../api/fieldDefinitions';
import { useSnackbar } from '../context/SnackbarContext';
import { useFieldDefinitions } from '../hooks/useFieldDefinitions';
import { distinctGroups } from '../utils/customFieldGroups';
import { ENTITY_KIND_KEYS } from '../utils/entityLabels';
import FieldDefinitionDialog from './FieldDefinitionDialog';
import LoadError from './LoadError';
import MigrateFieldDialog from './MigrateFieldDialog';
import PurgeFieldDialog from './PurgeFieldDialog';
import RetiredCustomFields from './RetiredCustomFields';
import RetireFieldDialog from './RetireFieldDialog';

// T7's replacement for the v1 CustomFieldsSettings (which edited a plain list
// of names via /users/custom-fields). v2 definitions carry a type,
// constraints, sensitivity, and standards-projection target, so this is now a
// typed-definition manager: create/edit/retire a FieldDefinition (ADR 0046).
//
// Structure (the migration UI, #3376, extends the same pieces):
//   CustomFieldsSettings   container: data hook + active list + dialog state
//   RetiredCustomFields    the separate retired section (Restore / purge)
//   RetireFieldDialog      the "Retire field" confirmation (values are kept)
//   MigrateFieldDialog     review/confirm/apply of a breaking-change migration
//                          (reached only from a refused guarded edit, never on save)
//   PurgeFieldDialog       irreversible purge, gated on typing the field key
export default function CustomFieldsSettings() {
  const { t, i18n } = useTranslation();
  const { showSuccess } = useSnackbar();
  const {
    definitions,
    retiredDefinitions,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleRetire,
    handleRestore,
    handlePurge,
    handleMove,
  } = useFieldDefinitions(undefined, { includeRetired: true });

  // Fetch the existing definitions on mount. Without this the list is always
  // empty until a create/edit/delete happens in the same session, so an
  // existing field could never be edited, deleted, or reordered (issue #1210's
  // reorder UI is the latest thing to depend on it). LinkFieldTypesSettings
  // does the same.
  useEffect(() => {
    void refresh();
  }, [refresh]);

  const [dialogOpen, setDialogOpen] = useState(false);
  const [editingDefinition, setEditingDefinition] = useState<FieldDefinition | null>(null);
  const [retireTarget, setRetireTarget] = useState<FieldDefinition | null>(null);
  const [retireBusy, setRetireBusy] = useState(false);
  const [purgeTarget, setPurgeTarget] = useState<FieldDefinition | null>(null);
  const [purgeBusy, setPurgeBusy] = useState(false);

  // Breaking-change migration (ADR 0046 decision 2, #3376): the refused edit's
  // definition, the attempted input that seeds the new definition, and the
  // confirmed new-definition input handed to the review dialog.
  const [migrateFrom, setMigrateFrom] = useState<FieldDefinition | null>(null);
  const [migrateSeed, setMigrateSeed] = useState<FieldDefinitionInput | null>(null);
  const [migrateInput, setMigrateInput] = useState<FieldDefinitionInput | null>(null);
  const [defineOpen, setDefineOpen] = useState(false);

  // Stable identity: the define dialog re-seeds its form when this changes.
  const migration = useMemo(
    () => (migrateFrom && migrateSeed ? { from: migrateFrom, seed: migrateSeed } : null),
    [migrateFrom, migrateSeed],
  );

  const startMigration = (attempted: FieldDefinitionInput) => {
    setMigrateFrom(editingDefinition);
    setMigrateSeed(attempted);
    setMigrateInput(null);
    setDefineOpen(true);
  };

  const endMigration = () => {
    setDefineOpen(false);
    setMigrateFrom(null);
    setMigrateSeed(null);
    setMigrateInput(null);
  };

  const handleMigrationApplied = (result: FieldDefinitionMigrationResult) => {
    showSuccess(
      t('customFields.migrate.appliedToast', {
        migrated: result.migrated,
        name: result.new_definition.label,
      }),
    );
    void refresh();
  };

  const openCreate = () => {
    setEditingDefinition(null);
    setDialogOpen(true);
  };

  const openEdit = (def: FieldDefinition) => {
    setEditingDefinition(def);
    setDialogOpen(true);
  };

  const handleSave = async (input: FieldDefinitionInput) => {
    if (editingDefinition) {
      await handleUpdate(editingDefinition.id, input);
      showSuccess(t('customFields.updateSuccess'));
    } else {
      await handleCreate(input);
      showSuccess(t('customFields.createSuccess'));
    }
  };

  const handleRetireConfirm = async () => {
    if (!retireTarget) return;
    setRetireBusy(true);
    try {
      await handleRetire(retireTarget.id);
      showSuccess(t('customFields.retireSuccess'));
    } catch {
      // error surfaced by the hook's notifier path
    } finally {
      setRetireTarget(null);
      setRetireBusy(false);
    }
  };

  const handleRestoreClick = async (def: FieldDefinition) => {
    try {
      await handleRestore(def.id);
      showSuccess(t('customFields.restoreSuccess'));
    } catch {
      // error surfaced by the hook's notifier path
    }
  };

  const handlePurgeConfirm = async () => {
    if (!purgeTarget) return;
    setPurgeBusy(true);
    try {
      const count = await handlePurge(purgeTarget.id, purgeTarget.key);
      showSuccess(
        count > 0 ? t('customFields.purgeSuccessCount', { count }) : t('customFields.purgeSuccess'),
      );
    } catch {
      // error surfaced by the hook's notifier path
    } finally {
      setPurgeTarget(null);
      setPurgeBusy(false);
    }
  };

  const sensitivityColor = (s: string) =>
    s === 'secret' ? 'error' : s === 'private' ? 'warning' : 'default';

  return (
    <>
      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
            <TuneIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
            <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
              {t('settings.customFields.title')}
            </Typography>
          </Box>
          <Divider sx={{ mb: 1.5 }} />

          <Stack spacing={1.5}>
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('settings.customFields.description')}
            </Typography>

            {error && <LoadError message={error} onRetry={() => void refresh()} />}

            {loading ? (
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('settings.customFields.loading')}
              </Typography>
            ) : (
              <>
                {definitions.length > 0 ? (
                  <List dense sx={{ py: 0 }}>
                    {definitions.map((def, index) => (
                      <ListItem
                        key={def.id}
                        // Issue #2677: a flex row, not MUI's absolutely
                        // positioned secondaryAction, which drew the actions on
                        // top of the chips when the row was narrow. Below `sm`
                        // the actions drop to their own right-aligned line.
                        sx={{
                          px: 0,
                          display: 'flex',
                          flexDirection: { xs: 'column', sm: 'row' },
                          alignItems: { xs: 'stretch', sm: 'center' },
                          gap: 0.5,
                        }}
                      >
                        <ListItemText
                          sx={{ flex: 1, minWidth: 0, m: 0 }}
                          primary={def.label}
                          // Chips render <div>s, which a <p> secondary line cannot contain.
                          slotProps={{ secondary: { component: 'div' } }}
                          secondary={
                            <Box sx={{ display: 'flex', gap: 0.5, flexWrap: 'wrap', mt: 0.5 }}>
                              {def.target && def.target !== 'contact' && (
                                <Chip
                                  label={t(ENTITY_KIND_KEYS[def.target])}
                                  size="small"
                                  color="primary"
                                  variant="outlined"
                                />
                              )}
                              <Chip
                                label={t(`customFields.types.${def.type}`)}
                                size="small"
                                variant="outlined"
                              />
                              {def.constraints?.multi && (
                                <Chip
                                  label={t('customFields.multiShort')}
                                  size="small"
                                  variant="outlined"
                                />
                              )}
                              <Chip
                                label={t(
                                  `customFields.sensitivity${def.sensitivity.charAt(0).toUpperCase()}${def.sensitivity.slice(1)}`,
                                )}
                                size="small"
                                color={sensitivityColor(def.sensitivity)}
                                variant="outlined"
                              />
                              {def.group && (
                                <Chip label={def.group} size="small" variant="outlined" />
                              )}
                              {def.projection !== 'internal-only' && (
                                <Chip label={def.projection} size="small" variant="outlined" />
                              )}
                            </Box>
                          }
                        />
                        <Box
                          sx={{
                            display: 'flex',
                            flexWrap: 'wrap',
                            justifyContent: 'flex-end',
                            flexShrink: 0,
                          }}
                        >
                          <IconButton
                            size="small"
                            onClick={() => void handleMove(def.id, -1)}
                            disabled={index === 0}
                            aria-label={t('settings.customFields.moveUp', { name: def.label })}
                          >
                            <ArrowUpwardIcon fontSize="small" />
                          </IconButton>
                          <IconButton
                            size="small"
                            onClick={() => void handleMove(def.id, 1)}
                            disabled={index === definitions.length - 1}
                            aria-label={t('settings.customFields.moveDown', { name: def.label })}
                          >
                            <ArrowDownwardIcon fontSize="small" />
                          </IconButton>
                          <Button
                            size="small"
                            startIcon={<EditIcon fontSize="small" />}
                            onClick={() => openEdit(def)}
                          >
                            {t('common.edit')}
                          </Button>
                          <Button
                            size="small"
                            color="warning"
                            startIcon={<ArchiveIcon fontSize="small" />}
                            onClick={() => setRetireTarget(def)}
                            aria-label={t('settings.customFields.retireAria', { name: def.label })}
                            sx={{ minHeight: 44 }}
                          >
                            {t('settings.customFields.retire')}
                          </Button>
                        </Box>
                      </ListItem>
                    ))}
                  </List>
                ) : error ? null : (
                  <Typography
                    variant="body2"
                    sx={{
                      color: 'text.secondary',
                      fontStyle: 'italic',
                    }}
                  >
                    {t('settings.customFields.noFields')}
                  </Typography>
                )}

                <Box>
                  <Button
                    variant="contained"
                    color="primary"
                    size="small"
                    startIcon={<AddIcon />}
                    onClick={openCreate}
                  >
                    {t('settings.customFields.add')}
                  </Button>
                </Box>

                <RetiredCustomFields
                  definitions={retiredDefinitions}
                  onRestore={(def) => void handleRestoreClick(def)}
                  onPurge={setPurgeTarget}
                />
              </>
            )}
          </Stack>
        </CardContent>
      </Card>

      <FieldDefinitionDialog
        open={dialogOpen}
        onClose={() => setDialogOpen(false)}
        onSave={handleSave}
        definition={editingDefinition}
        groupSuggestions={distinctGroups(definitions, i18n.language)}
        onMigrate={startMigration}
      />

      <FieldDefinitionDialog
        open={defineOpen}
        onClose={() => {
          // A successful save closes this dialog too; only a real cancel (no
          // input confirmed yet) abandons the migration.
          setDefineOpen(false);
        }}
        onSave={async (input) => {
          setMigrateInput(input);
        }}
        migration={migration}
      />

      <MigrateFieldDialog
        from={migrateInput ? migrateFrom : null}
        newDefinition={migrateInput}
        onClose={endMigration}
        onApplied={handleMigrationApplied}
        onRetireOld={(old) => {
          endMigration();
          setRetireTarget(old);
        }}
      />

      <RetireFieldDialog
        target={retireTarget}
        busy={retireBusy}
        onCancel={() => setRetireTarget(null)}
        onConfirm={() => void handleRetireConfirm()}
      />

      <PurgeFieldDialog
        target={purgeTarget}
        busy={purgeBusy}
        onCancel={() => setPurgeTarget(null)}
        onConfirm={() => void handlePurgeConfirm()}
      />
    </>
  );
}
