import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import CloseIcon from '@mui/icons-material/Close';
import CloudUploadIcon from '@mui/icons-material/CloudUpload';
import ErrorIcon from '@mui/icons-material/Error';
import FolderOpenIcon from '@mui/icons-material/FolderOpen';
import WarningIcon from '@mui/icons-material/Warning';
import {
  Alert,
  Box,
  Button,
  Chip,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControl,
  FormHelperText,
  IconButton,
  LinearProgress,
  MenuItem,
  Paper,
  Select,
  Step,
  StepLabel,
  Stepper,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TablePagination,
  TableRow,
  TextField,
  ToggleButton,
  ToggleButtonGroup,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import type { TFunction } from 'i18next';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { FIELD_TYPES } from '../api/fieldDefinitions';
import {
  type ColumnMapping,
  cancelImportSession,
  confirmImport,
  confirmVCFImport,
  type DiscoveredCustomProperty,
  getImportPreview,
  IMPORTABLE_CONTACT_FIELDS,
  type ImportDiagnostic,
  type ImportFieldMapping,
  type ImportMergeDiff,
  type ImportPreviewResponse,
  type ImportResult,
  type ImportRowEdit,
  type ImportRowPreview,
  type ImportUploadResponse,
  REPEATABLE_VALUE_FIELDS,
  type RowImportAction,
  uploadCSVForImport,
  uploadVCFForImport,
} from '../api/import';
import { useSnackbar } from '../context/SnackbarContext';
import { useDiscardGuard } from '../hooks/useDiscardGuard';
import { useFieldDefinitions } from '../hooks/useFieldDefinitions';
import { contactFieldLabel } from '../utils/contactFieldLabel';
import { isContactPickerSupported, pickContactsAsVCardFile } from '../utils/contactPicker';
import { EMPTY_VALUE } from '../utils/emptyValue';
import { getErrorMessage } from '../utils/errorHandler';
import { MAX_CSV_IMPORT_MB, MAX_VCF_IMPORT_MB } from '../utils/importLimits';
import { importWarningKey } from '../utils/importWarning';
import AppDialog from './AppDialog';
import ConfirmDiscardDialog from './ConfirmDiscardDialog';
import ContactAvatar from './ContactAvatar';
import DateField from './DateField';
import GlossaryText from './GlossaryText';
import ImportFixedAssignmentPicker from './ImportFixedAssignmentPicker';
import ImportIssuesReport from './ImportIssuesReport';
import Surface from './Surface';

interface ImportContactsDialogProps {
  open: boolean;
  onClose: () => void;
  onImportComplete: () => void;
}

type ImportStep = 'upload' | 'mapping' | 'customFields' | 'preview' | 'result';
type ImportType = 'csv' | 'vcf';

const CSV_STEP_KEYS = ['upload', 'mapColumns', 'review', 'done'] as const;
const VCF_STEP_KEYS = ['upload', 'review', 'done'] as const;
// Issue #514: when a VCF file carries unknown X-* properties, the wizard
// inserts a "Custom fields" promotion step between upload and review.
const VCF_WITH_CUSTOM_FIELDS_STEP_KEYS = ['upload', 'customFields', 'review', 'done'] as const;

// T56: the preview table is paginated client-side so a full address-book
// import (hundreds of rows) stays usable instead of mounting one Select per
// row.
const PREVIEW_PAGE_SIZE = 20;

export default function ImportContactsDialog({
  open,
  onClose,
  onImportComplete,
}: ImportContactsDialogProps) {
  const { t } = useTranslation();
  const theme = useTheme();
  // Below `sm` the dialog goes full screen and the stepper stacks its labels
  // under the icons so the last step ("Done") is not clipped (#2688).
  const phone = useMediaQuery(theme.breakpoints.down('sm'));
  const { showSuccess } = useSnackbar();
  const { definitions: allFieldDefinitions, refresh: refreshFieldDefinitions } =
    useFieldDefinitions();
  // An imported value is keyed to the contact, so only definitions that apply
  // to contacts can receive one; organisation, place and pet fields cannot
  // (issue #2567; the server rejects them too).
  const fieldDefinitions = useMemo(
    () => allFieldDefinitions.filter((def) => !def.target || def.target === 'contact'),
    [allFieldDefinitions],
  );

  // Step state
  const [activeStep, setActiveStep] = useState(0);
  const [step, setStep] = useState<ImportStep>('upload');
  const [importType, setImportType] = useState<ImportType>('csv');

  // Upload state
  const [uploadResponse, setUploadResponse] = useState<ImportUploadResponse | null>(null);
  const [mappings, setMappings] = useState<ColumnMapping[]>([]);

  // Issue #514: the discovered X-* properties this VCF import can promote to
  // custom fields (union across rows), and the per-property promotion
  // decisions sent back on confirm. Empty for CSV imports (no adapter
  // passthrough) and for VCF files that carried no X-* properties.
  const [customFieldCandidates, setCustomFieldCandidates] = useState<DiscoveredCustomProperty[]>(
    [],
  );
  const [fieldMappings, setFieldMappings] = useState<ImportFieldMapping[]>([]);
  // Issue #2909: a "map" decision with no field chosen cannot be applied --
  // the server rejects it -- so the step's Continue is blocked until every
  // "map" row names a definition.
  const fieldMappingIncomplete = fieldMappings.some(
    (m) => m.action === 'map' && !m.field_definition_id,
  );

  // Issue #2000: circles/tags every CSV-imported contact joins.
  const [fixedCircleIds, setFixedCircleIds] = useState<string[]>([]);
  const [fixedTagIds, setFixedTagIds] = useState<string[]>([]);

  // Preview state
  const [previewResponse, setPreviewResponse] = useState<ImportPreviewResponse | null>(null);
  const [rowActions, setRowActions] = useState<Map<number, string>>(new Map());
  const [previewPage, setPreviewPage] = useState(0);
  // #2184: the summary badges double as filters; null shows every row.
  const [previewFilter, setPreviewFilter] = useState<PreviewFilter | null>(null);

  // Issue #2186: corrections to rows that failed validation, by row_index.
  const [rowEdits, setRowEdits] = useState<Map<number, ImportRowEdit>>(new Map());

  // Result state
  const [importResult, setImportResult] = useState<ImportResult | null>(null);

  // Issue #3212 (WCAG 3.3.7 Redundant Entry): the file the user already chose,
  // and the step Back left, so the upload step can offer "Continue with this
  // file" instead of asking for the same file again. Both are null until a file
  // has been uploaded / Back has been pressed.
  const [uploadedFileName, setUploadedFileName] = useState<string | null>(null);
  const [resumeTo, setResumeTo] = useState<{ step: ImportStep; activeStep: number } | null>(null);

  // UI state
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [dragOver, setDragOver] = useState(false);

  // Reset dialog state
  const resetDialog = useCallback(() => {
    setActiveStep(0);
    setStep('upload');
    setImportType('csv');
    setUploadResponse(null);
    setMappings([]);
    setCustomFieldCandidates([]);
    setFieldMappings([]);
    setFixedCircleIds([]);
    setFixedTagIds([]);
    setPreviewResponse(null);
    setRowActions(new Map());
    setRowEdits(new Map());
    setPreviewPage(0);
    setPreviewFilter(null);
    setUploadedFileName(null);
    setResumeTo(null);
    setImportResult(null);
    setLoading(false);
    setError(null);
    setDragOver(false);
  }, []);

  // Issue #2664: the live server-side upload session, if any. Mirrored into a
  // ref so the unmount cleanup and every exit path release the same id exactly
  // once; a confirmed import (result step) has consumed its session.
  const sessionIdRef = useRef<string | null>(null);
  sessionIdRef.current = importResult
    ? null
    : (previewResponse?.session_id ?? uploadResponse?.session_id ?? null);
  const releaseSession = useCallback(() => {
    const id = sessionIdRef.current;
    sessionIdRef.current = null;
    if (id) void cancelImportSession(id);
  }, []);
  // Closing the dialog by any route (including the host unmounting it) must
  // not leave the session counting toward the server's per-user cap.
  useEffect(() => releaseSession, [releaseSession]);

  // Handle dialog close
  const handleClose = () => {
    releaseSession();
    resetDialog();
    onClose();
  };

  // Issue #2665: from the review step on (or once a row fix is saved) the
  // user's Keep/Skip/Merge decisions would be lost, so Escape, the X and Cancel
  // confirm first. The result step is finished work, not unsaved work.
  const dirty = step === 'customFields' || step === 'preview' || rowEdits.size > 0;
  const { guardedClose, confirmDialogProps, navigationGuardElement } = useDiscardGuard(
    dirty && step !== 'result',
    { onNavigationDiscard: handleClose },
  );
  const requestClose = () => guardedClose(handleClose);

  // Back to the upload step is non-destructive (#3212): the upload session,
  // the column mapping and the row decisions stay while the dialog is open, so
  // the user is not asked for the same file again. They are only discarded by
  // Cancel/Close or by choosing a different file (handleFileUpload).
  const backToUpload = () => {
    setResumeTo({ step, activeStep });
    setStep('upload');
    setActiveStep(0);
  };

  const continueWithChosenFile = () => {
    if (!resumeTo) return;
    setStep(resumeTo.step);
    setActiveStep(resumeTo.activeStep);
    setResumeTo(null);
  };

  // Handle file upload
  const handleFileUpload = async (file: File) => {
    const fileName = file.name.toLowerCase();
    const isCSV = fileName.endsWith('.csv');
    const isVCF = fileName.endsWith('.vcf');

    if (!isCSV && !isVCF) {
      setError(t('contacts.import.errors.invalidFile', 'Please select a valid CSV or VCF file'));
      return;
    }

    // Limits mirror the server's (see utils/importLimits.ts); the same number
    // feeds the check and the message so they cannot disagree (#2595).
    const maxMB = isVCF ? MAX_VCF_IMPORT_MB : MAX_CSV_IMPORT_MB;
    if (file.size > maxMB * 1024 * 1024) {
      setError(
        t('contacts.import.errors.fileTooLarge', 'File is too large. Maximum size is {{size}}MB', {
          size: maxMB,
        }),
      );
      return;
    }

    // A different file replaces the one kept by Back: release its session and
    // drop everything derived from it before the new upload starts.
    releaseSession();
    setUploadResponse(null);
    setPreviewResponse(null);
    setMappings([]);
    setCustomFieldCandidates([]);
    setFieldMappings([]);
    setRowActions(new Map());
    setRowEdits(new Map());
    setPreviewPage(0);
    setPreviewFilter(null);
    setUploadedFileName(null);
    setResumeTo(null);

    setLoading(true);
    setError(null);

    try {
      if (isVCF) {
        // VCF import - goes to a custom-fields promotion step when the file
        // carries unknown X-* properties, otherwise directly to preview.
        setImportType('vcf');
        const response = await uploadVCFForImport(file);
        setUploadedFileName(file.name);
        setPreviewResponse(response);
        setPreviewPage(0);
        setPreviewFilter(null);

        const candidates = collectCustomFieldCandidates(response.rows);
        setCustomFieldCandidates(candidates);
        setFieldMappings(initFieldMappings(candidates));

        // Initialize row actions based on suggested actions
        const initialActions = new Map<number, string>();
        response.rows.forEach((row) => {
          initialActions.set(row.row_index, row.suggested_action);
        });
        setRowActions(initialActions);

        if (candidates.length > 0) {
          // Issue #514: let the user map discovered X-* properties to custom
          // fields before reviewing the rows. Load the user's existing
          // definitions for the "map to existing field" dropdown.
          void refreshFieldDefinitions();
          setStep('customFields');
          setActiveStep(1);
        } else {
          setStep('preview');
          setActiveStep(1);
        }
      } else {
        // CSV import - needs column mapping
        setImportType('csv');
        const response = await uploadCSVForImport(file);
        setUploadedFileName(file.name);
        setUploadResponse(response);
        setMappings(response.suggested_mappings);
        setStep('mapping');
        setActiveStep(1);
      }
    } catch (err) {
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  // Handle file input change
  const handleFileInputChange = (event: React.ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0];
    if (file) {
      void handleFileUpload(file);
    }
    // Reset input value to allow re-selecting the same file
    event.target.value = '';
  };

  // Handle drag and drop
  const handleDragOver = (event: React.DragEvent) => {
    event.preventDefault();
    setDragOver(true);
  };

  const handleDragLeave = () => {
    setDragOver(false);
  };

  const handleDrop = (event: React.DragEvent) => {
    event.preventDefault();
    setDragOver(false);
    const file = event.dataTransfer.files?.[0];
    if (file) {
      void handleFileUpload(file);
    }
  };

  // Handle mapping change
  const handleMappingChange = (index: number, field: string) => {
    const newMappings = [...mappings];
    newMappings[index] = { ...newMappings[index], contact_field: field };
    setMappings(newMappings);
  };

  // Issue #2000: the optional fixed circle/tag ids, omitted when empty so the
  // request body is unchanged for imports that do not use the feature.
  const fixedIds = () => ({
    ...(fixedCircleIds.length > 0 && { assign_circle_ids: fixedCircleIds }),
    ...(fixedTagIds.length > 0 && { assign_tag_ids: fixedTagIds }),
  });

  // Handle preview generation
  const handleGeneratePreview = async () => {
    if (!uploadResponse) return;

    // Check if at least one field is mapped
    const hasMappings = mappings.some((m) => m.contact_field !== '');
    if (!hasMappings) {
      setError(t('contacts.import.errors.noMappings', 'Please map at least one column'));
      return;
    }

    setLoading(true);
    setError(null);

    try {
      const hasFixed = fixedCircleIds.length > 0 || fixedTagIds.length > 0;
      const response = hasFixed
        ? await getImportPreview(uploadResponse.session_id, mappings, fixedIds())
        : await getImportPreview(uploadResponse.session_id, mappings);
      setPreviewResponse(response);
      setPreviewPage(0);
      setPreviewFilter(null);

      // Initialize row actions based on suggested actions
      const initialActions = new Map<number, string>();
      response.rows.forEach((row) => {
        initialActions.set(row.row_index, row.suggested_action);
      });
      setRowActions(initialActions);
      setRowEdits(new Map());

      setStep('preview');
      setActiveStep(2);
    } catch (err) {
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  // Handle row action change
  const handleRowActionChange = (rowIndex: number, action: string) => {
    const newActions = new Map(rowActions);
    newActions.set(rowIndex, action);
    setRowActions(newActions);
  };

  // Issue #2186: saving a fix keeps the row (the server re-validates it at
  // confirm and reports it if it is still invalid).
  const handleRowEditSave = (edit: ImportRowEdit) => {
    setRowEdits((prev) => new Map(prev).set(edit.row_index, edit));
    handleRowActionChange(edit.row_index, 'add');
  };

  // T56 bulk controls: apply one action across the whole preview in a single
  // step so a full address-book import doesn't need per-row clicks.
  const handleAcceptAll = () => {
    if (!previewResponse) return;
    const newActions = new Map(rowActions);
    previewResponse.rows.forEach((row) => {
      // Errors are disabled in the UI and always stay skip; every other row
      // takes its own suggested action (add for new, update for duplicates,
      // skip for within-batch duplicates).
      if (row.validation_errors.length === 0) newActions.set(row.row_index, row.suggested_action);
    });
    setRowActions(newActions);
  };

  const handleSkipAll = () => {
    if (!previewResponse) return;
    const newActions = new Map(rowActions);
    previewResponse.rows.forEach((row) => {
      if (row.validation_errors.length === 0) newActions.set(row.row_index, 'skip');
    });
    setRowActions(newActions);
  };

  // Handle import confirmation
  const handleConfirmImport = async () => {
    if (!previewResponse) return;

    setLoading(true);
    setError(null);

    try {
      const actions: RowImportAction[] = [];
      rowActions.forEach((action, rowIndex) => {
        actions.push({ row_index: rowIndex, action: action as 'skip' | 'add' | 'update' });
      });

      // Issue #2186: send only the edits for rows that are still imported.
      const edits = [...rowEdits.values()].filter((e) => rowActions.get(e.row_index) !== 'skip');

      // Use appropriate confirm endpoint based on import type
      const hasFixed = fixedCircleIds.length > 0 || fixedTagIds.length > 0;
      const csvExtras = {
        ...(hasFixed ? fixedIds() : {}),
        ...(edits.length > 0 ? { row_edits: edits } : {}),
      };
      const result =
        importType === 'vcf'
          ? edits.length > 0
            ? await confirmVCFImport(previewResponse.session_id, actions, fieldMappings, edits)
            : await confirmVCFImport(previewResponse.session_id, actions, fieldMappings)
          : Object.keys(csvExtras).length > 0
            ? await confirmImport(previewResponse.session_id, actions, csvExtras)
            : await confirmImport(previewResponse.session_id, actions);

      setImportResult(result);
      setStep('result');
      setActiveStep(importType === 'vcf' ? 2 : 3); // VCF has fewer steps

      if (result.created > 0 || result.updated > 0) {
        showSuccess(
          t(
            'contacts.import.result.success',
            'Import completed: {{created}} created, {{updated}} updated',
            {
              created: result.created,
              updated: result.updated,
            },
          ),
        );
        onImportComplete();
      }
    } catch (err) {
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  };

  // Calculate summary counts
  const getSummaryCounts = () => {
    let toCreate = 0;
    let toUpdate = 0;
    let toSkip = 0;

    const byIndex = new Map((previewResponse?.rows ?? []).map((r) => [r.row_index, r]));
    rowActions.forEach((action, rowIndex) => {
      const row = byIndex.get(rowIndex);
      // A match with nothing to merge changes nothing: it counts with the
      // skipped rows, the same way its filter does (#2688).
      const effective = row ? effectiveAction(row, action) : action;
      if (effective === 'add') toCreate++;
      else if (effective === 'update') toUpdate++;
      else toSkip++;
    });

    return { toCreate, toUpdate, toSkip };
  };

  // Issue #164: import straight from the device's contacts via the W3C Contact
  // Picker (Chrome on Android). The selection becomes a VCF file and takes the
  // normal upload path. Cancelling the picker is not an error.
  const handlePickDeviceContacts = async () => {
    try {
      const file = await pickContactsAsVCardFile();
      if (file) await handleFileUpload(file);
    } catch {
      setError(t('contacts.import.upload.pickerError'));
    }
  };

  // Opens the native file picker. The input stays out of the tab order and the
  // accessibility tree (display:none); the visible "Choose file" button is the
  // keyboard- and screen-reader-reachable control (issue #2661).
  const openFilePicker = () => document.getElementById('import-file-input')?.click();

  // Render upload step
  const renderUploadStep = () => (
    <Box sx={{ py: 4 }}>
      {resumeTo && uploadedFileName && (
        <Box
          sx={{
            mb: 2,
            p: 2,
            border: 1,
            borderColor: 'divider',
            borderRadius: 2,
            display: 'flex',
            flexWrap: 'wrap',
            alignItems: 'center',
            gap: 1.5,
          }}
        >
          <Box sx={{ flex: '1 1 12rem', minWidth: 0 }}>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t('contacts.import.upload.selectedFile', 'Selected file')}
            </Typography>
            <Typography sx={{ fontWeight: 600, overflowWrap: 'anywhere' }}>
              {uploadedFileName}
            </Typography>
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t(
                'contacts.import.upload.selectedFileHint',
                'Your column choices and decisions are kept. Choose a different file below to start over.',
              )}
            </Typography>
          </Box>
          <Button variant="contained" onClick={continueWithChosenFile}>
            {t('contacts.import.upload.continueWithFile', 'Continue with this file')}
          </Button>
        </Box>
      )}
      <Box
        sx={{
          border: '2px dashed',
          borderColor: dragOver ? 'primary.main' : 'grey.400',
          borderRadius: 2,
          p: 6,
          textAlign: 'center',
          cursor: 'pointer',
          bgcolor: dragOver ? 'action.hover' : 'background.paper',
          transition: 'all 0.2s',
        }}
        onDragOver={handleDragOver}
        onDragLeave={handleDragLeave}
        onDrop={handleDrop}
        onClick={openFilePicker}
      >
        <input
          id="import-file-input"
          type="file"
          accept=".csv,.vcf"
          style={{ display: 'none' }}
          aria-label={t('contacts.import.upload.dragDrop')}
          onChange={handleFileInputChange}
          // The programmatic click would otherwise bubble to the drop zone.
          onClick={(e) => e.stopPropagation()}
        />
        <CloudUploadIcon aria-hidden sx={{ fontSize: 48, color: 'grey.500', mb: 2 }} />
        <Typography variant="h6" component="h3" gutterBottom>
          <GlossaryText
            text={t(
              'contacts.import.upload.dragDrop',
              'Drag and drop a CSV or VCF file here, or click to select',
            )}
            terms={['csv', 'vcf']}
          />
        </Typography>
        <Button
          variant="contained"
          startIcon={<FolderOpenIcon aria-hidden />}
          aria-describedby="import-file-formats"
          onClick={(e) => {
            // The drop zone's own click opens the picker for mouse users;
            // stop here so one press does not open it twice.
            e.stopPropagation();
            openFilePicker();
          }}
          sx={{ mb: 2 }}
        >
          {t('contacts.import.upload.chooseFile')}
        </Button>
        <Typography
          id="import-file-formats"
          variant="body2"
          sx={{
            color: 'text.secondary',
          }}
        >
          <GlossaryText
            text={t(
              'contacts.import.upload.supportedFormats',
              'Supported formats: CSV (spreadsheet), VCF (vCard)',
            )}
            terms={['vcard']}
          />
        </Typography>
        <Typography
          variant="body2"
          sx={{
            color: 'text.secondary',
            mt: 0.5,
          }}
        >
          {t('contacts.import.upload.maxSize', 'Maximum file size: 50MB (VCF) / 20MB (CSV)')}
        </Typography>
      </Box>
      {isContactPickerSupported() && (
        <Box sx={{ mt: 2, textAlign: 'center' }}>
          <Button variant="outlined" onClick={() => void handlePickDeviceContacts()}>
            {t('contacts.import.upload.pickFromDevice')}
          </Button>
          <Typography variant="body2" sx={{ color: 'text.secondary', mt: 0.5 }}>
            {t('contacts.import.upload.pickFromDeviceHint')}
          </Typography>
        </Box>
      )}
    </Box>
  );

  // Render mapping step
  const renderMappingStep = () => {
    if (!uploadResponse) return null;

    // "field#group" keys of single-slot targets mapped by more than one column. Repeatable
    // multi-value fields (email/phone/website/IM) are excluded — multiple columns there
    // legitimately become separate entries.
    const slotCounts = new Map<string, number>();
    mappings.forEach((m) => {
      if (!m.contact_field || REPEATABLE_VALUE_FIELDS.has(m.contact_field)) return;
      const key = `${m.contact_field}#${m.group}`;
      slotCounts.set(key, (slotCounts.get(key) ?? 0) + 1);
    });
    const conflictKeys = new Set<string>();
    slotCounts.forEach((count, key) => {
      if (count > 1) conflictKeys.add(key);
    });
    const mappingKey = (m: ColumnMapping) => `${m.contact_field}#${m.group}`;
    const conflictLabels = Array.from(
      new Set(
        mappings
          .filter((m) => m.contact_field && conflictKeys.has(mappingKey(m)))
          .map((m) => contactFieldLabel(t, m.contact_field)),
      ),
    );

    return (
      <Box>
        <Typography
          variant="body2"
          sx={{
            color: 'text.secondary',
            mb: 2,
          }}
        >
          {t(
            'contacts.import.mapping.description',
            "Match your CSV columns to contact fields. Columns marked 'Ignore' will not be imported.",
          )}
        </Typography>
        {conflictLabels.length > 0 && (
          <Alert severity="warning" sx={{ mb: 2 }}>
            {t(
              'contacts.import.mapping.duplicateWarning',
              'These single-value fields are mapped to more than one column; only the last column will be used: {{fields}}',
              { fields: conflictLabels.join(', ') },
            )}
          </Alert>
        )}
        <ImportFixedAssignmentPicker
          circleIds={fixedCircleIds}
          tagIds={fixedTagIds}
          onChange={({ circleIds, tagIds }) => {
            setFixedCircleIds(circleIds);
            setFixedTagIds(tagIds);
          }}
        />
        <TableContainer component={Paper} sx={{ maxHeight: 400 }}>
          <Table stickyHeader size="small">
            <TableHead>
              <TableRow>
                <TableCell>{t('contacts.import.mapping.csvColumn', 'CSV column')}</TableCell>
                <TableCell>{t('contacts.import.mapping.sampleData', 'Sample')}</TableCell>
                <TableCell>{t('contacts.import.mapping.mapsTo', 'Maps to')}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {mappings.map((mapping, index) => {
                const isConflict = !!mapping.contact_field && conflictKeys.has(mappingKey(mapping));
                return (
                  // biome-ignore lint/suspicious/noArrayIndexKey: import column mappings, no stable id
                  <TableRow key={index}>
                    <TableCell>
                      <Typography
                        variant="body2"
                        data-user-content
                        sx={{
                          fontWeight: 'medium',
                        }}
                      >
                        {mapping.csv_column}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography
                        variant="body2"
                        noWrap
                        data-user-content
                        sx={{
                          color: 'text.secondary',
                          maxWidth: 150,
                        }}
                      >
                        {uploadResponse.sample_data[0]?.[index] || EMPTY_VALUE}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <FormControl size="small" sx={{ minWidth: 180 }} error={isConflict}>
                        <Select
                          value={mapping.contact_field}
                          onChange={(e) => handleMappingChange(index, e.target.value)}
                          displayEmpty
                          inputProps={{
                            'aria-label': t('contacts.import.mapping.mapsToFor', {
                              column: mapping.csv_column,
                            }),
                          }}
                        >
                          <MenuItem value="">
                            <em>{t('contacts.import.mapping.ignore', '-- Ignore --')}</em>
                          </MenuItem>
                          {IMPORTABLE_CONTACT_FIELDS.map((field) => (
                            <MenuItem key={field} value={field}>
                              {contactFieldLabel(t, field)}
                            </MenuItem>
                          ))}
                        </Select>
                        {isConflict && (
                          <FormHelperText>
                            {t('contacts.import.mapping.duplicateField', 'Mapped more than once')}
                          </FormHelperText>
                        )}
                      </FormControl>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>
      </Box>
    );
  };

  // Render the issue #514 custom-fields promotion step: for each discovered
  // X-* property, the user picks whether to keep it as opaque passthrough
  // (default), map it into an existing custom-field definition, or promote it
  // to a newly-created one (label + type; the key and vCard projection are
  // derived server-side from the property name).
  const renderCustomFieldsStep = () => {
    if (customFieldCandidates.length === 0) return null;

    const updateMapping = (propertyName: string, patch: Partial<ImportFieldMapping>) => {
      setFieldMappings((prev) =>
        prev.map((m) => (m.property_name === propertyName ? { ...m, ...patch } : m)),
      );
    };

    return (
      <Box>
        <Typography
          variant="body2"
          sx={{
            color: 'text.secondary',
            mb: 2,
          }}
        >
          {t(
            'contacts.import.customFields.description',
            'This file contains custom X- properties your app doesn\'t know yet. Turn them into searchable custom fields, or keep them as-is ("passthrough"): kept properties are saved untouched with the contact and exported again later, but cannot be searched or edited here.',
          )}
        </Typography>
        <TableContainer component={Paper} sx={{ maxHeight: 400 }}>
          <Table stickyHeader size="small">
            <TableHead>
              <TableRow>
                <TableCell>{t('contacts.import.customFields.property', 'Property')}</TableCell>
                <TableCell>
                  {t('contacts.import.customFields.sampleValue', 'Sample value')}
                </TableCell>
                <TableCell>{t('contacts.import.customFields.promoteTo', 'Promote to')}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {customFieldCandidates.map((candidate) => {
                const mapping = fieldMappings.find((m) => m.property_name === candidate.name);
                const action = mapping?.action ?? 'ignore';
                return (
                  <TableRow key={candidate.name}>
                    <TableCell>
                      <Typography
                        variant="body2"
                        sx={{
                          fontWeight: 'medium',
                        }}
                      >
                        {candidate.name}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography
                        variant="body2"
                        noWrap
                        sx={{
                          color: 'text.secondary',
                          maxWidth: 160,
                        }}
                      >
                        {candidate.value || EMPTY_VALUE}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap' }}>
                        <FormControl size="small" sx={{ minWidth: 180 }}>
                          <Select
                            value={action}
                            slotProps={{ input: { 'aria-label': `${candidate.name} action` } }}
                            onChange={(e) =>
                              updateMapping(candidate.name, {
                                action: e.target.value as ImportFieldMapping['action'],
                              })
                            }
                          >
                            <MenuItem value="ignore">
                              {t(
                                'contacts.import.customFields.keepAsPassthrough',
                                'Keep as passthrough',
                              )}
                            </MenuItem>
                            <MenuItem value="map" disabled={fieldDefinitions.length === 0}>
                              <Box>
                                {t(
                                  'contacts.import.customFields.mapToExisting',
                                  'Map to existing field',
                                )}
                                {fieldDefinitions.length === 0 && (
                                  <Typography variant="caption" sx={{ display: 'block' }}>
                                    {t(
                                      'contacts.import.customFields.help.mapEmpty',
                                      'You have no custom fields yet. Choose "Create new field" to make one from this property.',
                                    )}
                                  </Typography>
                                )}
                              </Box>
                            </MenuItem>
                            <MenuItem value="create">
                              {t('contacts.import.customFields.createNew', 'Create new field')}
                            </MenuItem>
                          </Select>
                          <FormHelperText>
                            {action === 'ignore' &&
                              t(
                                'contacts.import.customFields.help.ignore',
                                'Saved untouched with the contact and exported again later, but not searchable or editable here. Nothing is lost.',
                              )}
                            {action === 'map' &&
                              t(
                                'contacts.import.customFields.help.map',
                                'Put the value into a custom field you already created, so it is searchable and editable.',
                              )}
                            {action === 'create' &&
                              t(
                                'contacts.import.customFields.help.create',
                                'Make a new searchable custom field from this property and fill it in for every imported contact.',
                              )}
                          </FormHelperText>
                        </FormControl>
                        {action === 'map' && (
                          <FormControl
                            size="small"
                            sx={{ minWidth: 220 }}
                            error={!mapping?.field_definition_id}
                          >
                            <Select
                              value={mapping?.field_definition_id ?? ''}
                              displayEmpty
                              slotProps={{ input: { 'aria-label': `${candidate.name} field` } }}
                              onChange={(e) =>
                                updateMapping(candidate.name, {
                                  field_definition_id: e.target.value as string,
                                })
                              }
                            >
                              <MenuItem value="" disabled>
                                <em>
                                  {t('contacts.import.customFields.selectField', 'Select a field…')}
                                </em>
                              </MenuItem>
                              {fieldDefinitions.map((def) => (
                                <MenuItem key={def.id} value={def.id}>
                                  {def.label}
                                </MenuItem>
                              ))}
                            </Select>
                            {!mapping?.field_definition_id && (
                              <FormHelperText>
                                {t(
                                  'contacts.import.customFields.help.chooseField',
                                  'Choose a field, or pick another action',
                                )}
                              </FormHelperText>
                            )}
                          </FormControl>
                        )}
                        {action === 'create' && (
                          <>
                            <TextField
                              size="small"
                              label={t('contacts.import.customFields.label', 'Label')}
                              value={mapping?.label ?? ''}
                              onChange={(e) =>
                                updateMapping(candidate.name, { label: e.target.value })
                              }
                              sx={{ minWidth: 180 }}
                              slotProps={{ input: { 'aria-label': `${candidate.name} label` } }}
                            />
                            <FormControl size="small" sx={{ minWidth: 130 }}>
                              <Select
                                value={mapping?.type ?? 'text'}
                                slotProps={{ input: { 'aria-label': `${candidate.name} type` } }}
                                onChange={(e) =>
                                  updateMapping(candidate.name, { type: e.target.value as string })
                                }
                              >
                                {FIELD_TYPES.map((type) => (
                                  <MenuItem key={type} value={type}>
                                    {t(`customFields.types.${type}`)}
                                  </MenuItem>
                                ))}
                              </Select>
                            </FormControl>
                          </>
                        )}
                      </Box>
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>
      </Box>
    );
  };

  // Render preview step
  const renderPreviewStep = () => {
    if (!previewResponse) return null;

    const { toCreate, toUpdate, toSkip } = getSummaryCounts();
    // A row with a saved fix is not an open error any more: the server
    // re-checks it on import (#2668).
    const errorCount = previewResponse.rows.filter((r) => hasOpenErrors(r, rowEdits)).length;

    // T96: how many duplicate/within-batch rows still sit on their seeded
    // default action, i.e. how many conflicts remain to be consciously
    // resolved ("Resolve conflicts (N remaining)").
    const conflictRows = previewResponse.rows.filter(
      (r) => r.validation_errors.length === 0 && isConflictRow(r),
    );
    // A no-op match has nothing to resolve (#2688).
    const conflictsRemaining = conflictRows.filter(
      (r) =>
        !isNoopMatch(r) &&
        (rowActions.get(r.row_index) ?? r.suggested_action) === r.suggested_action,
    ).length;

    // T56: client-side page of the preview rows. Rows whose index lands on
    // the current page are the only ones mounted, so a full address-book
    // import never mounts hundreds of cards at once.
    const filteredRows = previewResponse.rows.filter((r) =>
      rowMatchesFilter(
        r,
        rowActions.get(r.row_index) ?? r.suggested_action,
        previewFilter,
        rowEdits,
      ),
    );
    const pageStart = previewPage * PREVIEW_PAGE_SIZE;
    const pageRows = filteredRows.slice(pageStart, pageStart + PREVIEW_PAGE_SIZE);
    const toggleFilter = (next: PreviewFilter) => {
      setPreviewFilter((current) => (current === next ? null : next));
      setPreviewPage(0);
    };
    const clearFilter = () => {
      setPreviewFilter(null);
      setPreviewPage(0);
    };

    return (
      <Box>
        <FileDiagnosticsBanner
          diagnostics={[
            ...(previewResponse.file_diagnostics ?? []),
            ...(uploadResponse?.file_diagnostics ?? []),
          ]}
        />
        {previewResponse.fixed_assignment && (
          <Alert severity="info" role="status" sx={{ mb: 2 }}>
            {t(
              'contacts.import.fixedAssignment.summary',
              'Every imported contact will be added to: {{groups}}. Up to {{count}} memberships will be added.',
              {
                groups: [
                  ...previewResponse.fixed_assignment.circles,
                  ...previewResponse.fixed_assignment.tags,
                ]
                  .map((g) => g.name)
                  .join(', '),
                total: previewResponse.fixed_assignment.membership_count,
              },
            )}
          </Alert>
        )}
        {/* Summary */}
        <Box sx={{ mb: 2, display: 'flex', gap: 1, flexWrap: 'wrap', alignItems: 'center' }}>
          <Chip
            icon={<CheckCircleIcon />}
            label={t('contacts.import.preview.toCreate', '{{count}} to create', {
              count: toCreate,
            })}
            color="success"
            variant={previewFilter === 'add' ? 'filled' : 'outlined'}
            aria-pressed={previewFilter === 'add'}
            onClick={() => toggleFilter('add')}
          />
          <Chip
            icon={<WarningIcon />}
            label={t('contacts.import.preview.toUpdate', '{{count}} to update', {
              count: toUpdate,
            })}
            color="warning"
            variant={previewFilter === 'update' ? 'filled' : 'outlined'}
            aria-pressed={previewFilter === 'update'}
            onClick={() => toggleFilter('update')}
          />
          <Chip
            label={t('contacts.import.preview.toSkip', '{{count}} to skip', { count: toSkip })}
            variant={previewFilter === 'skip' ? 'filled' : 'outlined'}
            aria-pressed={previewFilter === 'skip'}
            onClick={() => toggleFilter('skip')}
          />
          {errorCount > 0 && (
            <Chip
              icon={<ErrorIcon />}
              label={t('contacts.import.preview.errors', '{{count}} with errors', {
                count: errorCount,
              })}
              color="error"
              variant={previewFilter === 'errors' ? 'filled' : 'outlined'}
              aria-pressed={previewFilter === 'errors'}
              onClick={() => toggleFilter('errors')}
            />
          )}
          {previewFilter !== null && (
            <Button size="small" onClick={clearFilter}>
              {t('contacts.import.preview.showAll', 'Show all')}
            </Button>
          )}
          <Box sx={{ flexGrow: 1 }} />
          <Button size="small" onClick={handleAcceptAll}>
            {t('contacts.import.preview.resolveAllAsMerged', 'Resolve all as merged')}
          </Button>
          <Button size="small" onClick={handleSkipAll}>
            {t('contacts.import.preview.skipAll', 'Skip all')}
          </Button>
        </Box>

        {/* T96 conflict heading. The "no matches" copy is only accurate when
            there were never any conflicts: once one exists, even a fully
            resolved set is not "everything below will be added as new". */}
        {conflictsRemaining > 0 ? (
          <Typography variant="subtitle2" component="h3" sx={{ mb: 1 }}>
            {t(
              'contacts.import.preview.resolveConflicts',
              'Resolve conflicts ({{count}} remaining)',
              {
                count: conflictsRemaining,
              },
            )}
          </Typography>
        ) : conflictRows.length > 0 ? (
          <Typography variant="subtitle2" component="h3" sx={{ mb: 1 }}>
            {t(
              'contacts.import.preview.allResolved',
              'All conflicts resolved — review the decisions below.',
            )}
          </Typography>
        ) : (
          <Typography
            variant="body2"
            sx={{
              color: 'text.secondary',
              mb: 1,
            }}
          >
            {t(
              'contacts.import.preview.noConflicts',
              'No duplicate matches — everything below will be added as new.',
            )}
          </Typography>
        )}

        {/* Per-row decision cards */}
        <Box
          sx={{
            display: 'flex',
            flexDirection: 'column',
            gap: 1.5,
            maxHeight: 420,
            overflowY: 'auto',
          }}
        >
          {filteredRows.length === 0 && (
            <Typography variant="body2" sx={{ color: 'text.secondary', py: 2 }}>
              {t('contacts.import.preview.noRowsMatch', 'No rows match this filter.')}
            </Typography>
          )}
          {pageRows.map((row) => (
            <ImportRowCard
              key={row.row_index}
              row={row}
              action={rowActions.get(row.row_index) ?? row.suggested_action}
              onActionChange={(action) => handleRowActionChange(row.row_index, action)}
              edit={rowEdits.get(row.row_index)}
              onEditSave={handleRowEditSave}
            />
          ))}
        </Box>
        {filteredRows.length > PREVIEW_PAGE_SIZE && (
          <TablePagination
            component="div"
            count={filteredRows.length}
            page={previewPage}
            rowsPerPage={PREVIEW_PAGE_SIZE}
            rowsPerPageOptions={[PREVIEW_PAGE_SIZE]}
            onPageChange={(_, newPage) => setPreviewPage(newPage)}
          />
        )}
      </Box>
    );
  };

  // Render result step
  const renderResultStep = () => {
    if (!importResult) return null;

    return (
      <Box sx={{ py: 2 }}>
        <Alert severity="success" sx={{ mb: 2 }}>
          {t('contacts.import.result.title', 'Import complete')}
        </Alert>

        <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1 }}>
          <Typography>
            <CheckCircleIcon color="success" sx={{ verticalAlign: 'middle', mr: 1 }} />
            {t('contacts.import.result.created', '{{count}} contacts created', {
              count: importResult.created,
            })}
          </Typography>
          <Typography>
            <WarningIcon color="warning" sx={{ verticalAlign: 'middle', mr: 1 }} />
            {t('contacts.import.result.updated', '{{count}} contacts updated', {
              count: importResult.updated,
            })}
          </Typography>
          <Typography
            sx={{
              color: 'text.secondary',
            }}
          >
            {t('contacts.import.result.skipped', '{{count}} rows skipped', {
              count: importResult.skipped,
            })}
          </Typography>
        </Box>

        <ImportIssuesReport issues={importResult.issues} />
      </Box>
    );
  };

  // Render current step content
  const renderStepContent = () => {
    switch (step) {
      case 'upload':
        return renderUploadStep();
      case 'mapping':
        return renderMappingStep();
      case 'customFields':
        return renderCustomFieldsStep();
      case 'preview':
        return renderPreviewStep();
      case 'result':
        return renderResultStep();
      default:
        return null;
    }
  };

  // Render action buttons
  const renderActions = () => {
    switch (step) {
      case 'upload':
        return <Button onClick={requestClose}>{t('common.cancel', 'Cancel')}</Button>;
      case 'mapping':
        return (
          <>
            <Button onClick={backToUpload}>{t('common.back', 'Back')}</Button>
            <Button
              variant="contained"
              onClick={() => void handleGeneratePreview()}
              disabled={loading}
            >
              {t('common.continue', 'Continue')}
            </Button>
          </>
        );
      case 'customFields':
        return (
          <>
            <Button onClick={backToUpload}>{t('common.back', 'Back')}</Button>
            <Button
              variant="contained"
              onClick={() => {
                setStep('preview');
                setActiveStep(2);
              }}
              disabled={loading || fieldMappingIncomplete}
            >
              {t('common.continue', 'Continue')}
            </Button>
          </>
        );
      case 'preview':
        return (
          <>
            <Button
              onClick={() => {
                if (importType === 'vcf') {
                  if (customFieldCandidates.length > 0) {
                    // VCF with discovered X-* properties goes back to the
                    // custom-fields promotion step.
                    setStep('customFields');
                    setActiveStep(1);
                  } else {
                    // VCF without candidates goes back to upload.
                    backToUpload();
                  }
                } else {
                  // CSV goes back to mapping
                  setStep('mapping');
                  setActiveStep(1);
                }
              }}
              disabled={loading}
            >
              {t('common.back', 'Back')}
            </Button>
            <Button onClick={requestClose} disabled={loading}>
              {t('common.cancel', 'Cancel')}
            </Button>
            <Button
              variant="contained"
              onClick={() => void handleConfirmImport()}
              disabled={loading}
              startIcon={loading ? <CircularProgress size={16} color="inherit" /> : undefined}
            >
              {loading
                ? t('contacts.import.preview.importing', 'Importing…')
                : t('contacts.import.preview.applyDecisions', 'Apply decisions ({{count}})', {
                    count:
                      previewResponse?.rows.filter(
                        (r) => r.validation_errors.length === 0 || rowEdits.has(r.row_index),
                      ).length ?? 0,
                  })}
            </Button>
          </>
        );
      case 'result':
        return (
          <Button variant="contained" onClick={handleClose}>
            {t('contacts.import.result.done', 'Done')}
          </Button>
        );
      default:
        return null;
    }
  };

  return (
    <AppDialog open={open} onClose={requestClose} maxWidth="md" fullWidth fullScreen={phone}>
      {navigationGuardElement}
      <ConfirmDiscardDialog {...confirmDialogProps} />
      <DialogTitle>
        <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
          {t('contacts.import.title', 'Import contacts')}
          <IconButton onClick={requestClose} size="small" aria-label={t('common.close')}>
            <CloseIcon />
          </IconButton>
        </Box>
      </DialogTitle>

      <DialogContent dividers>
        {/* Stepper - different steps for CSV vs VCF; VCF gains a custom-fields
            step only when the file carried X-* properties (issue #514). */}
        <Stepper
          activeStep={activeStep}
          alternativeLabel={phone}
          sx={{ mb: 3 }}
          role="list"
          aria-label={t('contacts.import.title', 'Import contacts')}
        >
          {(importType === 'vcf'
            ? customFieldCandidates.length > 0
              ? VCF_WITH_CUSTOM_FIELDS_STEP_KEYS
              : VCF_STEP_KEYS
            : CSV_STEP_KEYS
          ).map((key, index) => (
            <Step
              key={key}
              role="listitem"
              aria-current={index === activeStep ? 'step' : undefined}
            >
              <StepLabel>{t(`contacts.import.steps.${key}`)}</StepLabel>
            </Step>
          ))}
        </Stepper>

        {/* Loading indicator */}
        {loading && <LinearProgress sx={{ mb: 2 }} />}

        {/* Error alert */}
        {error && (
          <Alert severity="error" sx={{ mb: 2 }} onClose={() => setError(null)}>
            {error}
          </Alert>
        )}

        {/* Step content */}
        {renderStepContent()}
      </DialogContent>

      <DialogActions>{renderActions()}</DialogActions>
    </AppDialog>
  );
}

// --- T96 review-step helpers (T96) -------------------------------

// PreviewFilter is the set of review-step filters the summary badges toggle
// (#2184). 'add' | 'update' | 'skip' match a row's CURRENT action, so the badge
// count and the filtered list always agree; 'errors' matches invalid rows.
type PreviewFilter = 'add' | 'update' | 'skip' | 'errors';

function rowMatchesFilter(
  row: ImportRowPreview,
  action: string,
  filter: PreviewFilter | null,
  edits: Map<number, ImportRowEdit>,
): boolean {
  if (filter === null) return true;
  if (filter === 'errors') return hasOpenErrors(row, edits);
  const effective = effectiveAction(row, action);
  if (filter === 'skip') return effective !== 'add' && effective !== 'update';
  return effective === filter;
}

// hasOpenErrors: a validation error the user has not answered with a saved fix.
function hasOpenErrors(row: ImportRowPreview, edits: Map<number, ImportRowEdit>): boolean {
  return row.validation_errors.length > 0 && !edits.has(row.row_index);
}

// isNoopMatch: the row matched an existing record and Merge would change
// nothing ("No changes — the records already match").
function isNoopMatch(row: ImportRowPreview): boolean {
  return (
    !!row.duplicate_match &&
    !!row.merge_diff &&
    (row.merge_diff.updated ?? []).length === 0 &&
    (row.merge_diff.added ?? []).length === 0
  );
}

// effectiveAction: the action the summary counts and filters use. A no-op
// "update" is counted with the skipped rows.
function effectiveAction(row: ImportRowPreview, action: string): string {
  return action === 'update' && isNoopMatch(row) ? 'skip' : action;
}

// The fix form edits name, email and phone only. Any other validation error
// (a birthday or anniversary written as a row error by an older server, an
// unparseable card) can never be made valid there, so the form is not offered
// and the row says what to do instead (#2667, mirrors Android #2610). The
// messages are the backend's ValidateImportedContact / parse failures; the
// fixable ones name a name, email or phone.
function hasUnfixableError(row: ImportRowPreview): boolean {
  return row.validation_errors.some((error) => {
    const text = error.toLowerCase();
    return (
      text.startsWith('failed to parse') ||
      !['name', 'email', 'phone'].some((w) => text.includes(w))
    );
  });
}

// isConflictRow reports whether a row needs a conscious decision: it matches an
// existing record (duplicate_match) or duplicates an earlier row of the same
// import (batch_duplicate_of).
function isConflictRow(row: ImportRowPreview): boolean {
  return !!row.duplicate_match || row.batch_duplicate_of !== null;
}

// --- issue #514 custom-fields promotion step helpers -------------

// collectCustomFieldCandidates flattens the per-row custom_field_candidates
// into a deduplicated list (one entry per property name, first value seen),
// the union that drives the promotion step.
function collectCustomFieldCandidates(rows: ImportRowPreview[]): DiscoveredCustomProperty[] {
  const seen = new Map<string, DiscoveredCustomProperty>();
  rows.forEach((row) => {
    (row.custom_field_candidates ?? []).forEach((candidate) => {
      if (!seen.has(candidate.name)) seen.set(candidate.name, candidate);
    });
  });
  return Array.from(seen.values());
}

// titleCaseFromProperty derives a default definition label from a vCard X-
// property name (x-favorite-color -> "Favorite Color"), matching the
// server-side derivation in createOrReuseImportedFieldDefinition.
function titleCaseFromProperty(name: string): string {
  return name
    .replace(/^x-/i, '')
    .split(/[^a-zA-Z0-9]+/)
    .filter(Boolean)
    .map((word) => word.charAt(0).toUpperCase() + word.slice(1))
    .join(' ');
}

// initFieldMappings seeds the promotion decisions: a property whose projection
// already matches an existing definition defaults to "map" (the export
// round-trip, pre-selected); everything else defaults to "keep as passthrough".
function initFieldMappings(candidates: DiscoveredCustomProperty[]): ImportFieldMapping[] {
  return candidates.map((candidate) => ({
    property_name: candidate.name,
    action: candidate.matched_definition_id ? 'map' : 'ignore',
    field_definition_id: candidate.matched_definition_id ?? '',
    label: candidate.matched_definition_label ?? titleCaseFromProperty(candidate.name),
    type: 'text',
  }));
}

const IMPORT_DIFF_KIND_LABELS: Record<string, string> = {
  email: 'email',
  phone: 'phone',
  address: 'address',
  url: 'website',
  impp: 'IM',
  online_service: 'Online profile',
};

// ImportMergeDiffSummary renders what "Merge" will change on the matched
// existing contact: appended entries (+ new phone: ...) and overwritten
// scalars (Job title: A → B). The backend always sends updated/added as arrays
// (never null — trap #8), but a stray null from a proxy/older server must not
// crash the render, so both are guarded with ?? [].
function ImportMergeDiffSummary({ diff }: { diff: ImportMergeDiff }) {
  const { t } = useTranslation();
  const updated = diff.updated ?? [];
  const added = diff.added ?? [];
  if (updated.length === 0 && added.length === 0) {
    return (
      <Typography
        variant="caption"
        sx={{
          color: 'text.secondary',
          display: 'block',
        }}
      >
        {t('contacts.import.preview.noDiff', 'No changes — the records already match.')}
      </Typography>
    );
  }
  return (
    <Box sx={{ mt: 0.5 }}>
      <Typography variant="caption" sx={{ fontWeight: 600 }}>
        {t('contacts.import.preview.diffTitle', 'Will merge:')}
      </Typography>
      {added.map((a, i) => (
        <Typography
          // biome-ignore lint/suspicious/noArrayIndexKey: import diff rows, no stable id
          key={`added-${i}`}
          variant="caption"
          sx={{
            display: 'block',
            color: 'text.secondary',
          }}
        >
          {t('contacts.import.preview.diffAdded', '+ new {{kind}}: {{value}}', {
            kind: t(
              `contacts.import.preview.kind.${a.kind}`,
              IMPORT_DIFF_KIND_LABELS[a.kind] || a.kind,
            ),
            value: a.value,
          })}
        </Typography>
      ))}
      {updated.map((u, i) => (
        <Typography
          // biome-ignore lint/suspicious/noArrayIndexKey: import diff rows, no stable id
          key={`updated-${i}`}
          variant="caption"
          sx={{
            display: 'block',
            color: 'text.secondary',
          }}
        >
          {t('contacts.import.preview.diffUpdated', '{{label}}: {{old}} → {{new}}', {
            label: contactFieldLabel(t, u.field, u.label),
            old: u.old || '—',
            new: u.new,
          })}
        </Typography>
      ))}
    </Box>
  );
}

function isDateConcept(concept: string | undefined): concept is DateConcept {
  return concept === 'birthday' || concept === 'anniversary';
}

// applyEdit overlays a saved fix on the parsed contact the card summarises.
function applyEdit(
  parsed: ImportRowPreview['parsed_contact'],
  edit: ImportRowEdit | undefined,
): ImportRowPreview['parsed_contact'] {
  if (!edit) return parsed;
  const merged = { ...parsed };
  for (const key of ['firstname', 'lastname', 'email', 'phone'] as const) {
    const value = edit[key];
    if (value === undefined) continue;
    if (value === '') delete merged[key];
    else merged[key] = value;
  }
  return merged;
}

// The date concepts (issue #2720) a row's warn diagnostics name, in a stable
// order. These are the rows whose fix form offers a birthday/anniversary field.
const DATE_CONCEPTS = ['birthday', 'anniversary'] as const;
type DateConcept = (typeof DATE_CONCEPTS)[number];

function dateWarningConcepts(row: ImportRowPreview): DateConcept[] {
  return DATE_CONCEPTS.filter((c) =>
    (row.diagnostics ?? []).some((d) => d.severity === 'warn' && d.concept === c),
  );
}

// diagnosticText: the localized text for a known concept (issue #2653: an
// invalid birthday/anniversary is dropped, the contact still imports), else the
// adapter's own message (an unknown concept is still worth showing).
function diagnosticText(t: TFunction, d: ImportDiagnostic): string {
  const key = importWarningKey(d.concept);
  return key ? t(key) : d.message;
}

// FileDiagnosticsBanner shows the file-level notices of the upload (issue
// #2669: concept 'encoding' when a CSV that was not UTF-8 was read as
// Windows-1252). The same notice can arrive on both the upload and preview
// responses, so it is shown once.
function FileDiagnosticsBanner({ diagnostics }: { diagnostics: ImportDiagnostic[] }) {
  const { t } = useTranslation();
  const seen = new Set<string>();
  const unique = diagnostics.filter((d) => {
    const key = `${d.concept ?? ''}|${d.message}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
  return (
    <>
      {unique.map((d) => (
        <Alert
          key={`${d.concept ?? ''}|${d.message}`}
          severity={d.severity === 'warn' ? 'warning' : 'info'}
          sx={{ mb: 2 }}
        >
          {d.concept === 'encoding'
            ? t(
                'contacts.import.fileDiagnostic.encoding',
                "This file isn't UTF-8, so it was read as Windows-1252. Check that accented characters look right before you import.",
              )
            : d.message}
        </Alert>
      ))}
    </>
  );
}

// ImportRowCard is one contact's decision card in the review step: name,
// match/diff summary, and the Merge / Keep Both / Discard New choice. Merge is
// only offered when the row matched an EXISTING record — a within-batch
// duplicate (batch_duplicate_of without a DB match) has nothing to merge into.
function ImportRowCard({
  row,
  action,
  onActionChange,
  edit,
  onEditSave,
}: {
  row: ImportRowPreview;
  action: string;
  onActionChange: (action: 'skip' | 'add' | 'update') => void;
  edit?: ImportRowEdit;
  onEditSave: (edit: ImportRowEdit) => void;
}) {
  const { t } = useTranslation();
  const hasErrors = row.validation_errors.length > 0;
  // Issue #2186: a saved fix re-enables the row's decision buttons.
  const fixed = hasErrors && !!edit;
  const unfixable = hasErrors && !fixed && hasUnfixableError(row);
  // Issue #2720: a row whose warning names a date can have that date repaired
  // here; the repaired concept's warning is replaced by the saved value.
  const dateConcepts = dateWarningConcepts(row);
  const nameFixable = hasErrors && !unfixable;
  const canFix = nameFixable || dateConcepts.length > 0;
  const [fixing, setFixing] = useState(false);
  const [draft, setDraft] = useState({
    firstname: edit?.firstname ?? row.parsed_contact.firstname ?? '',
    lastname: edit?.lastname ?? row.parsed_contact.lastname ?? '',
    email: edit?.email ?? row.parsed_contact.email ?? '',
    phone: edit?.phone ?? row.parsed_contact.phone ?? '',
    birthday: edit?.birthday ?? '',
    anniversary: edit?.anniversary ?? '',
  });
  // #2668: once a fix is saved the card summarises the edited values (an
  // empty edit removes the value, as the server does).
  const shown = fixed ? applyEdit(row.parsed_contact, edit) : row.parsed_contact;
  const name =
    [shown.firstname, shown.lastname].filter(Boolean).join(' ').trim() ||
    t('contacts.import.preview.unnamed', 'Unnamed');
  const sub = shown.email || shown.phone || '';
  const canMerge = !hasErrors && !!row.duplicate_match;
  // #2185: Keep both / Discard new only make sense against a duplicate; a
  // plain new row is just Keep or Skip. Same underlying add/skip values.
  const isDuplicate = !!row.duplicate_match || row.batch_duplicate_of !== null;

  const reasonLabel = (reason: string) => {
    switch (reason) {
      case 'email':
        return t('duplicates.reason.email');
      case 'name':
        return t('duplicates.reason.name');
      case 'phone':
        return t('duplicates.reason.phone');
      default:
        return reason;
    }
  };

  return (
    <Surface
      role="group"
      variant="inset"
      aria-labelledby={`import-row-${row.row_index}`}
      sx={{ p: 1.5 }}
    >
      <Box sx={{ display: 'flex', gap: 1.5, alignItems: 'flex-start' }}>
        <ContactAvatar
          firstname={shown.firstname}
          lastname={shown.lastname}
          name={name}
          seed={[name, shown.email].filter(Boolean).join('|')}
          sx={{ width: 36, height: 36, fontSize: '1rem', flexShrink: 0 }}
        />
        <Box sx={{ minWidth: 0, flex: 1 }}>
          <Typography
            id={`import-row-${row.row_index}`}
            variant="body2"
            data-user-content
            sx={{ fontWeight: 500 }}
          >
            {name}
          </Typography>
          {sub && (
            <Typography
              variant="caption"
              data-user-content
              sx={{
                color: 'text.secondary',
              }}
            >
              {sub}
            </Typography>
          )}

          {fixed ? (
            <Typography variant="caption" sx={{ display: 'block', color: 'text.secondary' }}>
              {t('contacts.import.preview.willRecheck', 'Will be re-checked on import')}
            </Typography>
          ) : hasErrors ? (
            <Box>
              {row.validation_errors.map((e, i) => (
                <Typography
                  // biome-ignore lint/suspicious/noArrayIndexKey: validation error strings, no stable id
                  key={i}
                  variant="caption"
                  color="error"
                  sx={{
                    display: 'block',
                  }}
                >
                  {e}
                </Typography>
              ))}
            </Box>
          ) : row.duplicate_match ? (
            <Typography
              variant="caption"
              sx={{
                display: 'block',
                color: 'warning.main',
              }}
            >
              {t('contacts.import.preview.duplicateOf', 'Matches: {{name}} ({{reason}})', {
                name: [
                  row.duplicate_match.existing_firstname,
                  row.duplicate_match.existing_lastname,
                ]
                  .filter(Boolean)
                  .join(' ')
                  .trim(),
                reason: reasonLabel(row.duplicate_match.match_reason),
              })}
            </Typography>
          ) : row.batch_duplicate_of !== null ? (
            <Typography
              variant="caption"
              sx={{
                display: 'block',
                color: 'warning.main',
              }}
            >
              {t(
                'contacts.import.preview.batchDuplicateOf',
                'Duplicates row {{row}} of this import',
                {
                  row: (row.batch_duplicate_of ?? 0) + 1,
                },
              )}
            </Typography>
          ) : (
            <Typography
              variant="caption"
              sx={{
                display: 'block',
                color: 'success.main',
              }}
            >
              {t('contacts.import.preview.newContact', 'New contact — no match found')}
            </Typography>
          )}

          {(row.diagnostics ?? [])
            .filter((d) => !(isDateConcept(d.concept) && edit?.[d.concept] !== undefined))
            .map((d) => (
              <Typography
                key={`${d.concept ?? ''}|${d.message}`}
                variant="caption"
                sx={{
                  display: 'block',
                  color: d.severity === 'warn' ? 'warning.dark' : 'text.secondary',
                }}
              >
                {diagnosticText(t, d)}
              </Typography>
            ))}
          {!hasErrors && edit && (
            <Typography variant="caption" sx={{ display: 'block', color: 'text.secondary' }}>
              {t('contacts.import.preview.dateFixSaved', 'Date fix saved')}
            </Typography>
          )}

          {!hasErrors && row.merge_diff && <ImportMergeDiffSummary diff={row.merge_diff} />}

          {unfixable && (
            <Typography
              variant="caption"
              sx={{ display: 'block', color: 'text.secondary', mt: 0.5 }}
            >
              {t(
                'contacts.import.preview.cannotFixHere',
                "This error can't be fixed here — skip the row or edit the contact after import",
              )}
            </Typography>
          )}
          {canFix && !fixing && (
            <Box sx={{ mt: 0.5, display: 'flex', gap: 1, alignItems: 'center' }}>
              <Button size="small" onClick={() => setFixing(true)}>
                {edit
                  ? t('contacts.import.preview.editFix', 'Edit fix')
                  : nameFixable
                    ? t('contacts.import.preview.fixRow', 'Fix this row')
                    : t('contacts.import.preview.fixDate', 'Fix date')}
              </Button>
            </Box>
          )}
          {canFix && fixing && (
            <Box
              sx={{ mt: 1, display: 'grid', gap: 1, gridTemplateColumns: { sm: '1fr 1fr' } }}
              // Issue #2665: Escape abandons just this form; it must not reach
              // the dialog, whose Escape handler would close the whole import.
              onKeyDown={(e) => {
                if (e.key === 'Escape') {
                  e.stopPropagation();
                  setFixing(false);
                }
              }}
            >
              {nameFixable &&
                (
                  [
                    ['firstname', t('contacts.import.preview.fixFirstName', 'First name')],
                    ['lastname', t('contacts.import.preview.fixLastName', 'Last name')],
                    ['email', t('contacts.import.preview.fixEmail', 'Email')],
                    ['phone', t('contacts.import.preview.fixPhone', 'Phone')],
                  ] as const
                ).map(([key, label]) => (
                  <TextField
                    key={key}
                    size="small"
                    label={label}
                    value={draft[key]}
                    onChange={(e) => setDraft((d) => ({ ...d, [key]: e.target.value }))}
                  />
                ))}
              {dateConcepts.map((concept) => (
                <DateField
                  key={concept}
                  size="small"
                  label={
                    concept === 'birthday'
                      ? t('contacts.import.preview.fixBirthday', 'Birthday')
                      : t('contacts.import.preview.fixAnniversary', 'Anniversary')
                  }
                  value={draft[concept]}
                  onChange={(v) => setDraft((d) => ({ ...d, [concept]: v }))}
                />
              ))}
              <Box sx={{ display: 'flex', gap: 1, gridColumn: '1 / -1' }}>
                <Button
                  size="small"
                  variant="contained"
                  onClick={() => {
                    // Only the fields the user actually changed are sent.
                    const next: ImportRowEdit = { row_index: row.row_index };
                    if (nameFixable) {
                      for (const key of ['firstname', 'lastname', 'email', 'phone'] as const) {
                        if (draft[key] !== (row.parsed_contact[key] ?? '')) next[key] = draft[key];
                      }
                    }
                    // The warned date was dropped by the importer, so any value
                    // typed here is a change; an untouched field is not sent.
                    for (const concept of dateConcepts) {
                      if (draft[concept] !== '') next[concept] = draft[concept];
                    }
                    onEditSave(next);
                    setFixing(false);
                  }}
                >
                  {t('contacts.import.preview.saveFix', 'Save fix')}
                </Button>
                <Button size="small" onClick={() => setFixing(false)}>
                  {t('common.cancel', 'Cancel')}
                </Button>
              </Box>
            </Box>
          )}
        </Box>
      </Box>
      <ToggleButtonGroup
        exclusive
        size="small"
        value={action}
        aria-label={t('contacts.import.preview.rowActions', 'Import action for {{name}}', {
          name,
        })}
        onChange={(_, next: 'skip' | 'add' | 'update' | null) => {
          if (next !== null) onActionChange(next);
        }}
        sx={{
          mt: 1,
          // The default MUI selected tint is a faint grey that reads as
          // disabled (#2185); use a solid primary fill so the choice is obvious.
          '& .MuiToggleButton-root.Mui-selected': {
            bgcolor: 'primary.main',
            color: 'primary.contrastText',
            fontWeight: 600,
          },
          '& .MuiToggleButton-root.Mui-selected:hover': { bgcolor: 'primary.dark' },
          // Unselected labels default to text.secondary, 4.37:1 on the review
          // card (axe color-contrast, #2688); primary text clears 4.5:1.
          '& .MuiToggleButton-root:not(.Mui-selected):not(.Mui-disabled)': {
            color: 'text.primary',
          },
        }}
      >
        <ToggleButton value="add" disabled={hasErrors && !fixed}>
          {isDuplicate
            ? t('contacts.import.preview.actionKeepBoth', 'Keep both')
            : t('contacts.import.preview.actionKeep', 'Keep')}
        </ToggleButton>
        {canMerge && (
          <ToggleButton value="update">
            {t('contacts.import.preview.actionMerge', 'Merge')}
          </ToggleButton>
        )}
        <ToggleButton value="skip" disabled={hasErrors && !fixed}>
          {isDuplicate
            ? t('contacts.import.preview.actionDiscard', 'Discard new')
            : t('contacts.import.preview.actionSkip', 'Skip')}
        </ToggleButton>
      </ToggleButtonGroup>
    </Surface>
  );
}
