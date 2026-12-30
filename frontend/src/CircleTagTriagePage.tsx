import {
  Alert,
  Box,
  Button,
  Chip,
  FormControl,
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
  TableRow,
  TextField,
  Typography,
  useMediaQuery,
  useTheme,
} from '@mui/material';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { addCircleMember, type Circle, createCircle, listAllCircles } from './api/circles';
import { type Contact, getContactsByLegacyCircle, getLegacyCircles } from './api/contacts';
import { addContactTag, createTag, listAllTags, type Tag } from './api/tags';
import LoadError from './components/LoadError';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { getErrorMessage, handleFetchError } from './utils/errorHandler';

type Classification = 'circle' | 'tag' | 'skip';

interface TriagedItem {
  original: string;
  name: string;
  classification: Classification;
  contactCount: number;
}

function isAlreadyExistsError(err: unknown): boolean {
  const e = err as
    | { status?: number; code?: string | number; response?: { status?: number } }
    | null
    | undefined;
  return e?.status === 409 || e?.code === 409 || e?.response?.status === 409;
}

function contactName(contact: Contact): string {
  return [contact.firstname, contact.lastname].filter(Boolean).join(' ') || contact.uid || '';
}

export default function CircleTagTriagePage() {
  const { t } = useTranslation();
  useDocumentTitle(t('triage.title'));
  const theme = useTheme();
  // Issue #1785: a horizontal stepper's labels never shrink, so below `sm` it
  // stacks vertically instead of pushing the page wider than the viewport.
  const compactStepper = useMediaQuery(theme.breakpoints.down('sm'));
  const [activeStep, setActiveStep] = useState(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // How many circles' contact counts failed to load (a partial failure: the list renders, but
  // those rows would otherwise silently read "0 contacts").
  const [countFailures, setCountFailures] = useState(0);
  const [items, setItems] = useState<TriagedItem[]>([]);
  const [applying, setApplying] = useState(false);
  const [applyProgress, setApplyProgress] = useState({ current: 0, total: 0 });
  const [applyResult, setApplyResult] = useState<string[]>([]);

  const steps = [t('triage.stepClassify'), t('triage.stepPreview'), t('triage.stepApply')];

  // Step 0: Collect distinct strings from legacy circles
  const collect = useCallback(async () => {
    setLoading(true);
    setError(null);
    setCountFailures(0);
    // Issue #4117: results persist across Back and repeated actions; only a
    // fresh collect (initial load, Retry, Refresh) clears them.
    setApplyResult([]);
    try {
      const allCircles = await getLegacyCircles();
      const distinct = Array.isArray(allCircles) ? allCircles : [];

      if (distinct.length === 0) {
        setItems([]);
        setLoading(false);
        return;
      }

      const triaged: TriagedItem[] = [];
      let failures = 0;
      for (const name of distinct) {
        try {
          const resp = await getContactsByLegacyCircle(name);
          triaged.push({
            original: name,
            name,
            classification: 'circle' as Classification,
            contactCount: resp.total ?? resp.contacts?.length ?? 0,
          });
        } catch {
          failures += 1;
          triaged.push({
            original: name,
            name,
            classification: 'circle' as Classification,
            contactCount: 0,
          });
        }
      }
      setCountFailures(failures);
      // Sort by contact count descending so the user sees the biggest groups first.
      triaged.sort((a, b) => b.contactCount - a.contactCount);
      setItems(triaged);
    } catch (err) {
      setError(handleFetchError(err, 'collecting legacy circles'));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void collect();
  }, [collect]);

  const handleClassificationChange = (index: number, classification: Classification) => {
    setItems((prev) => {
      const next = [...prev];
      next[index] = { ...next[index], classification };
      return next;
    });
  };

  const handleNameChange = (index: number, name: string) => {
    setItems((prev) => {
      const next = [...prev];
      next[index] = { ...next[index], name };
      return next;
    });
  };

  const circles = items.filter((i) => i.classification === 'circle');
  const tags = items.filter((i) => i.classification === 'tag');
  const skipped = items.filter((i) => i.classification === 'skip');

  const handleApply = async () => {
    setApplying(true);
    setApplyProgress({ current: 0, total: circles.length + tags.length });

    const results: string[] = [];

    // Create circles
    for (const item of circles) {
      try {
        await createCircle(item.name);
        results.push(t('triage.circleCreated', { name: item.name }));
      } catch (err) {
        // 409 on duplicate = success
        if (isAlreadyExistsError(err)) {
          results.push(t('triage.circleAlreadyExists', { name: item.name }));
        } else {
          results.push(
            t('triage.circleCreateFailed', { name: item.name, error: getErrorMessage(err) }),
          );
        }
      }
      setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
    }

    // Create tags
    for (const item of tags) {
      try {
        await createTag(item.name);
        results.push(t('triage.tagCreated', { name: item.name }));
      } catch (err) {
        // 409 on duplicate = success
        if (isAlreadyExistsError(err)) {
          results.push(t('triage.tagAlreadyExists', { name: item.name }));
        } else {
          results.push(
            t('triage.tagCreateFailed', { name: item.name, error: getErrorMessage(err) }),
          );
        }
      }
      setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
    }

    setApplyResult((prev) => [...prev, ...results]);
    setApplying(false);
  };

  const handleAddMembers = async () => {
    setApplying(true);
    const memeTotal = circles.length + tags.length;
    setApplyProgress({ current: 0, total: memeTotal });
    const results: string[] = [];

    // Resolve existing circle and tag IDs via list endpoints
    let allCircles: Circle[] = [];
    let allTags: Tag[] = [];
    try {
      [allCircles, allTags] = await Promise.all([listAllCircles(), listAllTags()]);
    } catch (err) {
      results.push(t('triage.fetchEntitiesFailed', { error: getErrorMessage(err) }));
      setApplyResult((prev) => [...prev, ...results]);
      setApplying(false);
      return;
    }

    const summarize = (summary: string, details: string[]) =>
      details.length > 0
        ? t('triage.memberSummaryWithDetails', {
            summary,
            details: details.join(', '),
          })
        : summary;

    for (const item of items.filter((i) => i.classification === 'circle')) {
      const entity = allCircles.find((c) => c.name === item.name);
      if (!entity) {
        results.push(t('triage.circleNotFound', { name: item.name }));
        setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
        continue;
      }

      try {
        const resp = await getContactsByLegacyCircle(item.original);
        const contacts = resp.contacts || [];
        let added = 0;
        let already = 0;
        let failed = 0;
        for (const c of contacts) {
          if (!c.uid) continue;
          try {
            await addCircleMember(entity.id, c.uid);
            added += 1;
          } catch (e: unknown) {
            if (isAlreadyExistsError(e)) {
              already += 1;
              continue;
            }
            failed += 1;
            results.push(
              t('triage.circleAddFailed', {
                contact: contactName(c),
                name: item.name,
                error: getErrorMessage(e),
              }),
            );
          }
        }
        const details: string[] = [];
        if (already > 0) details.push(t('triage.alreadyInCircle', { count: already }));
        if (failed > 0) details.push(t('triage.failedContacts', { count: failed }));
        results.push(
          summarize(t('triage.circleSummary', { count: added, name: item.name }), details),
        );
      } catch (err) {
        results.push(
          t('triage.circleContactsFailed', { name: item.name, error: getErrorMessage(err) }),
        );
      }
      setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
    }

    for (const item of items.filter((i) => i.classification === 'tag')) {
      const entity = allTags.find((tag) => tag.name === item.name);
      if (!entity) {
        results.push(t('triage.tagNotFound', { name: item.name }));
        setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
        continue;
      }

      try {
        const resp = await getContactsByLegacyCircle(item.original);
        const contacts = resp.contacts || [];
        let added = 0;
        let already = 0;
        let failed = 0;
        for (const c of contacts) {
          if (!c.uid) continue;
          try {
            await addContactTag(entity.id, c.uid);
            added += 1;
          } catch (e: unknown) {
            if (isAlreadyExistsError(e)) {
              already += 1;
              continue;
            }
            failed += 1;
            results.push(
              t('triage.tagAddFailed', {
                contact: contactName(c),
                name: item.name,
                error: getErrorMessage(e),
              }),
            );
          }
        }
        const details: string[] = [];
        if (already > 0) details.push(t('triage.alreadyTagged', { count: already }));
        if (failed > 0) details.push(t('triage.failedContacts', { count: failed }));
        results.push(summarize(t('triage.tagSummary', { count: added, name: item.name }), details));
      } catch (err) {
        results.push(
          t('triage.tagContactsFailed', { name: item.name, error: getErrorMessage(err) }),
        );
      }
      setApplyProgress((p) => ({ ...p, current: p.current + 1 }));
    }

    setApplyResult((prev) => [...prev, ...results]);
    setApplying(false);
  };

  return (
    <Box sx={{ maxWidth: 960, mx: 'auto', mt: 2, p: 2 }}>
      <Typography variant="h5" component="h1" gutterBottom>
        {t('triage.title')}
      </Typography>
      <Typography variant="body2" sx={{ marginBottom: '16px', color: 'text.secondary' }}>
        {t('triage.description')}
      </Typography>

      {error && <LoadError message={error} onRetry={() => void collect()} sx={{ mb: 2 }} />}
      {countFailures > 0 && (
        <Alert
          severity="warning"
          sx={{ mb: 2 }}
          action={
            <Button color="inherit" size="small" onClick={() => void collect()}>
              {t('common.retry')}
            </Button>
          }
        >
          {t('triage.countsPartial', { count: countFailures })}
        </Alert>
      )}

      <Stepper
        activeStep={activeStep}
        orientation={compactStepper ? 'vertical' : 'horizontal'}
        sx={{ mb: 3 }}
        role="list"
        aria-label={t('triage.title')}
      >
        {steps.map((label, index) => (
          <Step
            key={label}
            role="listitem"
            aria-current={index === activeStep ? 'step' : undefined}
          >
            <StepLabel>{label}</StepLabel>
          </Step>
        ))}
      </Stepper>

      {loading && <LinearProgress sx={{ mb: 2 }} />}

      {/* Step 0: Classify */}
      {activeStep === 0 &&
        !loading &&
        !error &&
        (items.length === 0 ? (
          <Paper sx={{ p: 3, textAlign: 'center' }}>
            <Typography
              sx={{
                color: 'text.secondary',
              }}
            >
              {t('triage.noLegacyCircles')}
            </Typography>
            <Button variant="outlined" sx={{ mt: 2 }} onClick={() => void collect()}>
              {t('triage.refresh')}
            </Button>
          </Paper>
        ) : (
          <>
            {compactStepper ? (
              <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.5 }}>
                {items.map((item, index) => (
                  <Paper key={item.original} variant="outlined" sx={{ p: 1.5 }}>
                    <TextField
                      size="small"
                      value={item.name}
                      onChange={(e) => handleNameChange(index, e.target.value)}
                      fullWidth
                      label={t('triage.colCircleName')}
                      slotProps={{
                        htmlInput: { 'aria-label': t('triage.colCircleName') },
                      }}
                    />
                    <Box sx={{ display: 'flex', gap: 1, alignItems: 'center', mt: 1 }}>
                      <Chip label={item.contactCount} size="small" />
                      <FormControl size="small" sx={{ flexGrow: 1, minWidth: 0 }}>
                        <Select
                          value={item.classification}
                          onChange={(e) =>
                            handleClassificationChange(index, e.target.value as Classification)
                          }
                          inputProps={{ 'aria-label': t('triage.colClassification') }}
                        >
                          <MenuItem value="circle">{t('triage.classificationCircle')}</MenuItem>
                          <MenuItem value="tag">{t('triage.classificationTag')}</MenuItem>
                          <MenuItem value="skip">{t('triage.classificationSkip')}</MenuItem>
                        </Select>
                      </FormControl>
                    </Box>
                  </Paper>
                ))}
              </Box>
            ) : (
              <TableContainer component={Paper}>
                <Table size="small">
                  <TableHead>
                    <TableRow>
                      <TableCell>{t('triage.colCircleName')}</TableCell>
                      <TableCell width={100}>{t('triage.colContactCount')}</TableCell>
                      <TableCell width={140}>{t('triage.colClassification')}</TableCell>
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {items.map((item, index) => (
                      <TableRow key={item.original}>
                        <TableCell>
                          <TextField
                            size="small"
                            value={item.name}
                            onChange={(e) => handleNameChange(index, e.target.value)}
                            fullWidth
                            variant="standard"
                            slotProps={{
                              htmlInput: { 'aria-label': t('triage.colCircleName') },
                            }}
                          />
                        </TableCell>
                        <TableCell>
                          <Chip label={item.contactCount} size="small" />
                        </TableCell>
                        <TableCell>
                          <FormControl size="small" fullWidth>
                            <Select
                              value={item.classification}
                              onChange={(e) =>
                                handleClassificationChange(index, e.target.value as Classification)
                              }
                              inputProps={{ 'aria-label': t('triage.colClassification') }}
                            >
                              <MenuItem value="circle">{t('triage.classificationCircle')}</MenuItem>
                              <MenuItem value="tag">{t('triage.classificationTag')}</MenuItem>
                              <MenuItem value="skip">{t('triage.classificationSkip')}</MenuItem>
                            </Select>
                          </FormControl>
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </TableContainer>
            )}
            <Typography
              variant="body2"
              sx={{
                color: 'text.secondary',
                mt: 2,
              }}
            >
              {t('triage.summary', {
                items: t('triage.summaryItems', { count: items.length }),
                circles: t('triage.summaryCircles', { count: circles.length }),
                tags: t('triage.summaryTags', { count: tags.length }),
                skipped: t('triage.summarySkipped', { count: skipped.length }),
              })}
            </Typography>
            <Box
              sx={{
                display: 'flex',
                justifyContent: 'flex-end',
                mt: 2,
              }}
            >
              <Button variant="contained" onClick={() => setActiveStep(1)}>
                {t('triage.next')}
              </Button>
            </Box>
          </>
        ))}

      {/* Step 1: Preview */}
      {activeStep === 1 && (
        <Paper sx={{ p: 2 }}>
          <Typography variant="h6" component="h2" gutterBottom>
            {t('triage.previewTitle')}
          </Typography>

          {circles.length > 0 && (
            <Box
              sx={{
                mb: 2,
              }}
            >
              <Typography variant="subtitle1" component="h3">
                {t('triage.circlesToCreate', { count: circles.length })}
              </Typography>
              <Box
                sx={{
                  display: 'flex',
                  flexWrap: 'wrap',
                  gap: 0.5,
                  mt: 0.5,
                }}
              >
                {circles.map((c) => (
                  <Chip key={c.name} label={`${c.name} (${c.contactCount})`} size="small" />
                ))}
              </Box>
            </Box>
          )}

          {tags.length > 0 && (
            <Box
              sx={{
                mb: 2,
              }}
            >
              <Typography variant="subtitle1" component="h3">
                {t('triage.tagsToCreate', { count: tags.length })}
              </Typography>
              <Box
                sx={{
                  display: 'flex',
                  flexWrap: 'wrap',
                  gap: 0.5,
                  mt: 0.5,
                }}
              >
                {tags.map((t) => (
                  <Chip key={t.name} label={`${t.name} (${t.contactCount})`} size="small" />
                ))}
              </Box>
            </Box>
          )}

          {skipped.length > 0 && (
            <Box
              sx={{
                mb: 2,
              }}
            >
              <Typography variant="subtitle1" component="h3">
                {t('triage.skipped', { count: skipped.length })}
              </Typography>
              <Box
                sx={{
                  display: 'flex',
                  flexWrap: 'wrap',
                  gap: 0.5,
                  mt: 0.5,
                }}
              >
                {skipped.map((s) => (
                  <Chip key={s.name} label={s.name} variant="outlined" size="small" />
                ))}
              </Box>
            </Box>
          )}

          <Box
            sx={{
              display: 'flex',
              justifyContent: 'space-between',
              mt: 2,
            }}
          >
            <Button onClick={() => setActiveStep(0)}>{t('triage.back')}</Button>
            <Button
              variant="contained"
              color="success"
              onClick={() => setActiveStep(2)}
              disabled={circles.length === 0 && tags.length === 0}
            >
              {t('triage.apply')}
            </Button>
          </Box>
        </Paper>
      )}

      {/* Step 2: Apply */}
      {activeStep === 2 && (
        <Paper sx={{ p: 2 }}>
          <Typography variant="h6" component="h2" gutterBottom>
            {t('triage.applyTitle')}
          </Typography>

          {applying && (
            <Box
              sx={{
                mb: 2,
              }}
            >
              <LinearProgress
                variant="determinate"
                value={(applyProgress.current / Math.max(applyProgress.total, 1)) * 100}
              />
              <Typography
                variant="body2"
                sx={{
                  color: 'text.secondary',
                  mt: 0.5,
                }}
              >
                {applyProgress.current} / {applyProgress.total}
              </Typography>
            </Box>
          )}

          <Box
            sx={{
              textAlign: 'center',
              py: 3,
            }}
          >
            <Typography sx={{ marginBottom: '16px', color: 'text.secondary' }}>
              {t('triage.applyDescription')}
            </Typography>
            <Box
              sx={{
                display: 'flex',
                gap: 2,
                justifyContent: 'center',
              }}
            >
              <Button variant="contained" onClick={() => void handleApply()} disabled={applying}>
                {t('triage.createEntities')}
              </Button>
              <Button
                variant="contained"
                onClick={() => void handleAddMembers()}
                disabled={applying}
              >
                {t('triage.addMembers')}
              </Button>
            </Box>
          </Box>

          {applyResult.length > 0 && (
            <Paper variant="outlined" sx={{ p: 1.5, maxHeight: 300, overflow: 'auto' }}>
              {applyResult.map((r, i) => (
                <Typography
                  // biome-ignore lint/suspicious/noArrayIndexKey: apply-result strings, no stable id
                  key={i}
                  variant="body2"
                  sx={{ fontFamily: 'monospace', fontSize: '0.85rem' }}
                >
                  {r}
                </Typography>
              ))}
            </Paper>
          )}

          <Box
            sx={{
              display: 'flex',
              justifyContent: 'space-between',
              mt: 2,
            }}
          >
            <Button onClick={() => setActiveStep(1)} disabled={applying}>
              {t('triage.back')}
            </Button>
            <Button component={Link} to="/circles" disabled={applying}>
              {t('triage.done')}
            </Button>
          </Box>
        </Paper>
      )}
    </Box>
  );
}
