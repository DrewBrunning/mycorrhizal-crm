import DownloadIcon from '@mui/icons-material/Download';
import InsightsIcon from '@mui/icons-material/Insights';
import TuneIcon from '@mui/icons-material/Tune';
import UploadIcon from '@mui/icons-material/Upload';
import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  CircularProgress,
  DialogActions,
  DialogContent,
  DialogTitle,
  Divider,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ApiError } from './api/client';
import { type ContactAddressSuggestion, suggestContactAddresses } from './api/dataSuggestions';
import {
  type ExportFormat,
  type ExportSelection,
  exportAccountBundle,
  exportContacts,
  exportContactsAsVcf,
  exportDataAsCsv,
} from './api/export';
import { getImportHistory, getImportRun, type ImportRowIssue, type ImportRun } from './api/import';
import { suggestRelationshipEdges } from './api/relationshipEdges';
import AppDialog from './components/AppDialog';
import ContactAddressSuggestions from './components/ContactAddressSuggestions';
import EntitiesFromContactsSettings from './components/EntitiesFromContactsSettings';
import ExportFieldPickerDialog from './components/ExportFieldPickerDialog';
import ImportContactsDialog from './components/ImportContactsDialog';
import ImportIssuesReport from './components/ImportIssuesReport';
import MeerkatImportDialog from './components/MeerkatImportDialog';
import MonicaImportDialog from './components/MonicaImportDialog';
import MycorrhizalImportDialog from './components/MycorrhizalImportDialog';
import RelationshipSuggestionsInbox from './components/RelationshipSuggestionsInbox';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { formatDateTime as formatLocalDateTime } from './timeFormat';
import { getErrorMessage, getErrorMessageOr, handleFetchError } from './utils/errorHandler';

export default function DataSettingsPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('nav.data'));
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState('');
  const [exportSuccess, setExportSuccess] = useState('');
  const [exportingVcf, setExportingVcf] = useState(false);
  const [exportVcfError, setExportVcfError] = useState('');
  const [exportVcfSuccess, setExportVcfSuccess] = useState('');
  // Issue #2678: the full-fidelity account bundle, behind a confirmation.
  const [bundleConfirmOpen, setBundleConfirmOpen] = useState(false);
  const [exportingBundle, setExportingBundle] = useState(false);
  const [exportBundleError, setExportBundleError] = useState('');
  const [exportBundleSuccess, setExportBundleSuccess] = useState('');
  const [pickerOpen, setPickerOpen] = useState(false);
  const [customExporting, setCustomExporting] = useState(false);
  const [customExportError, setCustomExportError] = useState('');
  const [customExportSuccess, setCustomExportSuccess] = useState('');

  // T56: the
  // bulk import entry point, reusing the exact same wizard the Contacts page
  // uses — one import flow, two doors.
  const [importOpen, setImportOpen] = useState(false);
  // Monica import assistant (issue #549) — a separate door into the same
  // preview→confirm contract, for users migrating from a live Monica account.
  const [monicaImportOpen, setMonicaImportOpen] = useState(false);
  // Meerkat import assistant (issue #550) — direct-DB upload for migrating
  // from an upstream meerkat-crm deployment.
  const [meerkatImportOpen, setMeerkatImportOpen] = useState(false);
  // Mycorrhizal account-bundle import source (issue #1260) — upload a bundle
  // produced by Export account bundle.
  const [mycorrhizalImportOpen, setMycorrhizalImportOpen] = useState(false);

  // Issue #651: persisted import run history, refreshed on mount and whenever
  // an import completes.
  const [importHistory, setImportHistory] = useState<ImportRun[]>([]);
  const [importHistoryError, setImportHistoryError] = useState('');

  const loadImportHistory = useCallback(async () => {
    try {
      setImportHistory(await getImportHistory());
      setImportHistoryError('');
    } catch (error) {
      setImportHistoryError(getErrorMessageOr(error, t('settings.data.import.history.loadError')));
    }
  }, [t]);

  // Issue #2465: the itemized report of one past run, loaded on demand.
  const [reportRun, setReportRun] = useState<ImportRun | null>(null);
  const [reportIssues, setReportIssues] = useState<ImportRowIssue[]>([]);
  const [reportLoading, setReportLoading] = useState(false);
  const [reportError, setReportError] = useState('');
  // Issue #4130: a slow report for a closed run must not overwrite or clear
  // the dialog opened for a later run.
  const reportRequestRef = useRef(0);

  const closeReport = () => {
    reportRequestRef.current += 1;
    setReportRun(null);
    setReportIssues([]);
    setReportError('');
    setReportLoading(false);
  };

  const openReport = async (run: ImportRun) => {
    const requestId = ++reportRequestRef.current;
    setReportRun(run);
    setReportIssues([]);
    setReportError('');
    setReportLoading(true);
    try {
      const detail = await getImportRun(run.id);
      if (reportRequestRef.current !== requestId) return;
      setReportIssues(detail.issues ?? []);
    } catch (error) {
      if (reportRequestRef.current !== requestId) return;
      setReportError(getErrorMessageOr(error, t('settings.data.import.history.reportLoadError')));
    } finally {
      if (reportRequestRef.current === requestId) {
        setReportLoading(false);
      }
    }
  };

  useEffect(() => {
    void loadImportHistory();
  }, [loadImportHistory]);

  // T104 + address suggestions: opt-in triggers for the inference engines,
  // plus the message state for the last run. Bumping relationshipLoadKey
  // reloads the relationship inbox below; an address scan stores its response
  // and passes it straight to the presentational address inbox.
  const [suggestingRelationships, setSuggestingRelationships] = useState(false);
  const [relationshipSuggestMessage, setRelationshipSuggestMessage] = useState<string | null>(null);
  const [relationshipSuggestError, setRelationshipSuggestError] = useState<string | null>(null);
  const [relationshipLoadKey, setRelationshipLoadKey] = useState(0);
  const [suggestingAddresses, setSuggestingAddresses] = useState(false);
  const [addressSuggestMessage, setAddressSuggestMessage] = useState<string | null>(null);
  const [addressSuggestError, setAddressSuggestError] = useState<string | null>(null);
  // Issue #4131: nothing is listed until an explicit scan returns suggestions;
  // a failed rescan keeps the previous result and only shows the error.
  const [addressSuggestions, setAddressSuggestions] = useState<ContactAddressSuggestion[] | null>(
    null,
  );

  const handleSuggestRelationships = async () => {
    setRelationshipSuggestError('');
    setRelationshipSuggestMessage('');
    setSuggestingRelationships(true);
    try {
      const result = await suggestRelationshipEdges();
      setRelationshipLoadKey((n) => n + 1);
      setRelationshipSuggestMessage(
        result.total > 0
          ? t('settings.data.propose.relationshipsGenerated', { count: result.total })
          : t('settings.data.propose.noRelationshipSuggestions'),
      );
    } catch (error) {
      handleFetchError(error, 'suggesting relationships');
      setRelationshipSuggestError(t('settings.data.propose.relationshipsError'));
    } finally {
      setSuggestingRelationships(false);
    }
  };

  const handleSuggestAddresses = async () => {
    setAddressSuggestError('');
    setAddressSuggestMessage('');
    setSuggestingAddresses(true);
    try {
      const result = await suggestContactAddresses();
      setAddressSuggestions(result.suggestions ?? []);
      setAddressSuggestMessage(
        result.total > 0
          ? t('settings.data.propose.addressesGenerated', { count: result.total })
          : t('settings.data.propose.noAddressSuggestions'),
      );
    } catch (error) {
      handleFetchError(error, 'suggesting addresses');
      setAddressSuggestError(t('settings.data.propose.addressesError'));
    } finally {
      setSuggestingAddresses(false);
    }
  };

  const handleExportData = async () => {
    setExportError('');
    setExportSuccess('');
    setExporting(true);

    try {
      await exportDataAsCsv();
      setExportSuccess(t('settings.export.success'));
    } catch (error) {
      const errorMessage = getErrorMessageOr(error, t('settings.export.error'));
      setExportError(errorMessage);
    } finally {
      setExporting(false);
    }
  };

  const handleExportBundle = async () => {
    setExportBundleError('');
    setExportBundleSuccess('');
    setExportingBundle(true);
    setBundleConfirmOpen(false);

    try {
      await exportAccountBundle();
      setExportBundleSuccess(t('settings.export.bundleSuccess'));
    } catch (error) {
      // A too-large bundle carries its own localized reason (used/max MiB);
      // anything else -- including a bare network failure -- reads generically.
      setExportBundleError(
        error instanceof ApiError && error.reasonCode
          ? getErrorMessage(error)
          : t('settings.export.bundleError'),
      );
    } finally {
      setExportingBundle(false);
    }
  };

  const handleExportVcf = async () => {
    setExportVcfError('');
    setExportVcfSuccess('');
    setExportingVcf(true);

    try {
      await exportContactsAsVcf();
      setExportVcfSuccess(t('settings.exportVcf.success'));
    } catch (error) {
      const errorMessage = getErrorMessageOr(error, t('settings.exportVcf.error'));
      setExportVcfError(errorMessage);
    } finally {
      setExportingVcf(false);
    }
  };

  const handleCustomExport = async (format: ExportFormat, selection: ExportSelection) => {
    setCustomExportError('');
    setCustomExportSuccess('');
    setCustomExporting(true);
    try {
      await exportContacts(format, selection);
      setCustomExportSuccess(t('settings.exportFieldPicker.success'));
    } catch (error) {
      const errorMessage = getErrorMessageOr(error, t('settings.exportFieldPicker.exportError'));
      setCustomExportError(errorMessage);
    } finally {
      setCustomExporting(false);
    }
  };

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <Typography variant="h5" component="h1" gutterBottom sx={{ mb: 1.5 }}>
        {t('settings.data.title')}
      </Typography>

      {/* Issue #2301 (ADR 0043 decision 9): user-triggered helper; scans nothing until opened. */}
      <EntitiesFromContactsSettings />

      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
            <InsightsIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
            <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
              {t('settings.data.propose.title')}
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
              {t('settings.data.propose.description')}
            </Typography>
            <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
              <Button
                variant="contained"
                size="small"
                startIcon={
                  suggestingRelationships ? (
                    <CircularProgress size={16} color="inherit" />
                  ) : undefined
                }
                onClick={() => void handleSuggestRelationships()}
                disabled={suggestingRelationships}
              >
                {suggestingRelationships
                  ? t('settings.data.propose.suggestingRelationships')
                  : t('settings.data.propose.suggestRelationships')}
              </Button>
              <Button
                variant="contained"
                size="small"
                startIcon={
                  suggestingAddresses ? <CircularProgress size={16} color="inherit" /> : undefined
                }
                onClick={() => void handleSuggestAddresses()}
                disabled={suggestingAddresses}
              >
                {suggestingAddresses
                  ? t('settings.data.propose.suggestingAddresses')
                  : t('settings.data.propose.suggestAddresses')}
              </Button>
            </Stack>
            {relationshipSuggestError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {relationshipSuggestError}
              </Alert>
            )}
            {relationshipSuggestMessage && (
              <Alert severity="info" role="status" sx={{ py: 0 }}>
                {relationshipSuggestMessage}
              </Alert>
            )}
            {addressSuggestError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {addressSuggestError}
              </Alert>
            )}
            {addressSuggestMessage && (
              <Alert severity="info" role="status" sx={{ py: 0 }}>
                {addressSuggestMessage}
              </Alert>
            )}
          </Stack>

          <RelationshipSuggestionsInbox loadKey={relationshipLoadKey} />
          {addressSuggestions !== null && (
            <ContactAddressSuggestions
              suggestions={addressSuggestions}
              loading={suggestingAddresses}
            />
          )}
        </CardContent>
      </Card>

      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
            <UploadIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
            <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
              {t('settings.data.import.title')}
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
              {t('settings.data.import.description')}
            </Typography>
            <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1}>
              <Button
                variant="contained"
                size="small"
                startIcon={<UploadIcon />}
                onClick={() => setImportOpen(true)}
              >
                {t('settings.data.import.importButton')}
              </Button>
              <Button variant="outlined" size="small" onClick={() => setMonicaImportOpen(true)}>
                {t('settings.data.import.monicaButton')}
              </Button>
              <Button variant="outlined" size="small" onClick={() => setMeerkatImportOpen(true)}>
                {t('settings.data.import.meerkatButton')}
              </Button>
              <Button
                variant="outlined"
                size="small"
                onClick={() => setMycorrhizalImportOpen(true)}
              >
                {t('settings.data.import.mycorrhizalButton')}
              </Button>
            </Stack>

            <Divider />
            <Typography variant="subtitle2" component="h3">
              {t('settings.data.import.history.title')}
            </Typography>
            {importHistoryError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {importHistoryError}
              </Alert>
            )}
            {importHistory.length === 0 ? (
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                }}
              >
                {t('settings.data.import.history.empty')}
              </Typography>
            ) : (
              <Box
                sx={{ overflowX: 'auto' }}
                tabIndex={0}
                role="region"
                aria-label={t('settings.data.import.history.title')}
              >
                <Table size="small">
                  <TableHead>
                    <TableRow>
                      <TableCell>{t('settings.data.import.history.colWhen')}</TableCell>
                      <TableCell>{t('settings.data.import.history.colFormat')}</TableCell>
                      <TableCell align="right">
                        {t('settings.data.import.history.colCreated')}
                      </TableCell>
                      <TableCell align="right">
                        {t('settings.data.import.history.colUpdated')}
                      </TableCell>
                      <TableCell align="right">
                        {t('settings.data.import.history.colSkipped')}
                      </TableCell>
                      <TableCell align="right">
                        {t('settings.data.import.history.colErrors')}
                      </TableCell>
                      <TableCell align="right">
                        {t('settings.data.import.history.colReport')}
                      </TableCell>
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {importHistory.map((run) => (
                      <TableRow key={run.id}>
                        <TableCell>{formatLocalDateTime(new Date(run.created_at))}</TableCell>
                        <TableCell>
                          {t(`settings.data.import.history.format.${run.format}`)}
                        </TableCell>
                        <TableCell align="right">{run.created}</TableCell>
                        <TableCell align="right">{run.updated}</TableCell>
                        <TableCell align="right">{run.skipped}</TableCell>
                        <TableCell align="right">{run.error_count}</TableCell>
                        <TableCell align="right">
                          {run.issue_count > 0 && (
                            <Button size="small" onClick={() => void openReport(run)}>
                              {t('settings.data.import.history.viewReport')}
                            </Button>
                          )}
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </Box>
            )}
          </Stack>
        </CardContent>
      </Card>

      <AppDialog open={reportRun !== null} onClose={closeReport} maxWidth="md" fullWidth>
        <DialogTitle>{t('settings.data.import.history.reportTitle')}</DialogTitle>
        <DialogContent>
          {reportRun && (
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {formatLocalDateTime(new Date(reportRun.created_at))}
            </Typography>
          )}
          {reportLoading && (
            <Box sx={{ display: 'flex', justifyContent: 'center', py: 2 }}>
              <CircularProgress size={24} />
            </Box>
          )}
          {reportError && (
            <Alert severity="error" sx={{ mt: 1 }}>
              {reportError}
            </Alert>
          )}
          {!reportLoading && !reportError && <ImportIssuesReport issues={reportIssues} />}
        </DialogContent>
        <DialogActions>
          <Button onClick={closeReport}>{t('common.close')}</Button>
        </DialogActions>
      </AppDialog>

      <AppDialog
        open={bundleConfirmOpen}
        onClose={() => setBundleConfirmOpen(false)}
        maxWidth="xs"
        fullWidth
      >
        <DialogTitle>{t('settings.export.bundleConfirmTitle')}</DialogTitle>
        <DialogContent>
          <Typography variant="body2">{t('settings.export.bundleConfirmMessage')}</Typography>
        </DialogContent>
        <DialogActions>
          <Button onClick={() => setBundleConfirmOpen(false)}>{t('common.cancel')}</Button>
          <Button variant="contained" onClick={() => void handleExportBundle()}>
            {t('settings.export.bundleConfirmAction')}
          </Button>
        </DialogActions>
      </AppDialog>

      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
            <DownloadIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
            <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
              {t('settings.export.title')}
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
              {t('settings.export.description')}
            </Typography>
            {/*
              Issue #861: the CSV is the user's own full backup, so it carries
              private/secret items and unconfirmed relationships that the
              vCard/JSContact exports hold back. Saying so before the download
              is the point — the sensitivity marker means "don't share this",
              and a user who assumes it also means "not in my backup file"
              would hand out more than they meant to.
            */}
            <Alert severity="info" role="status" sx={{ py: 0 }}>
              {t('settings.export.sensitivityNotice')}
            </Alert>
            {exportError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {exportError}
              </Alert>
            )}
            {exportSuccess && (
              <Alert severity="success" sx={{ py: 0 }}>
                {exportSuccess}
              </Alert>
            )}
            <Button
              variant="contained"
              size="small"
              startIcon={
                exporting ? <CircularProgress size={16} color="inherit" /> : <DownloadIcon />
              }
              onClick={() => void handleExportData()}
              disabled={exporting}
            >
              {exporting ? t('settings.export.exporting') : t('settings.export.downloadButton')}
            </Button>
            <Divider />
            <Typography variant="body2" sx={{ color: 'text.secondary' }}>
              {t('settings.export.bundleDescription')}
            </Typography>
            {exportBundleError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {exportBundleError}
              </Alert>
            )}
            {exportBundleSuccess && (
              <Alert severity="success" sx={{ py: 0 }}>
                {exportBundleSuccess}
              </Alert>
            )}
            <Box>
              <Button
                variant="outlined"
                size="small"
                startIcon={
                  exportingBundle ? (
                    <CircularProgress size={16} color="inherit" />
                  ) : (
                    <DownloadIcon />
                  )
                }
                onClick={() => setBundleConfirmOpen(true)}
                disabled={exportingBundle}
              >
                {exportingBundle
                  ? t('settings.export.bundleExporting')
                  : t('settings.export.bundleButton')}
              </Button>
            </Box>
          </Stack>
        </CardContent>
      </Card>

      <Card sx={{ mb: 2 }}>
        <CardContent sx={{ py: 1.5, '&:last-child': { pb: 1.5 } }}>
          <Box sx={{ display: 'flex', alignItems: 'center', mb: 1 }}>
            <DownloadIcon sx={{ mr: 1, color: 'text.secondary', fontSize: 20 }} />
            <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
              {t('settings.exportVcf.title')}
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
              {t('settings.exportVcf.description')}
            </Typography>
            {exportVcfError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {exportVcfError}
              </Alert>
            )}
            {exportVcfSuccess && (
              <Alert severity="success" sx={{ py: 0 }}>
                {exportVcfSuccess}
              </Alert>
            )}
            <Stack direction="row" spacing={1}>
              <Button
                variant="contained"
                size="small"
                startIcon={
                  exportingVcf ? <CircularProgress size={16} color="inherit" /> : <DownloadIcon />
                }
                onClick={() => void handleExportVcf()}
                disabled={exportingVcf}
              >
                {exportingVcf
                  ? t('settings.exportVcf.exporting')
                  : t('settings.exportVcf.downloadButton')}
              </Button>
              <Button
                variant="outlined"
                size="small"
                startIcon={<TuneIcon />}
                onClick={() => setPickerOpen(true)}
                disabled={customExporting}
              >
                {t('settings.exportFieldPicker.customExportButton')}
              </Button>
            </Stack>
            {customExportError && (
              <Alert severity="error" sx={{ py: 0 }}>
                {customExportError}
              </Alert>
            )}
            {customExportSuccess && (
              <Alert severity="success" sx={{ py: 0 }}>
                {customExportSuccess}
              </Alert>
            )}
          </Stack>
        </CardContent>
      </Card>

      <ExportFieldPickerDialog
        open={pickerOpen}
        onClose={() => setPickerOpen(false)}
        onExport={handleCustomExport}
      />

      <ImportContactsDialog
        open={importOpen}
        onClose={() => setImportOpen(false)}
        // Refresh the history but leave the dialog open: it shows its own
        // result step (with the Done button) once an import creates or updates
        // anything. Closing here raced that result step away before the user
        // could read it (and made the e2e specs' Done click flaky).
        onImportComplete={() => void loadImportHistory()}
      />

      <MonicaImportDialog
        open={monicaImportOpen}
        onClose={() => setMonicaImportOpen(false)}
        onImportComplete={() => {
          setMonicaImportOpen(false);
          void loadImportHistory();
        }}
      />

      <MeerkatImportDialog
        open={meerkatImportOpen}
        onClose={() => setMeerkatImportOpen(false)}
        onImportComplete={() => {
          setMeerkatImportOpen(false);
          void loadImportHistory();
        }}
      />

      <MycorrhizalImportDialog
        open={mycorrhizalImportOpen}
        onClose={() => setMycorrhizalImportOpen(false)}
        onImportComplete={() => {
          setMycorrhizalImportOpen(false);
          void loadImportHistory();
        }}
      />
    </Box>
  );
}
