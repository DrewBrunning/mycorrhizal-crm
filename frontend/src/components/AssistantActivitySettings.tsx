import SmartToyOutlinedIcon from '@mui/icons-material/SmartToyOutlined';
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
  DialogTitle,
  MenuItem,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography,
} from '@mui/material';
import type { TFunction } from 'i18next';
import { type FormEvent, useCallback, useEffect, useId, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  getMcpCall,
  listMcpCalls,
  MCP_CALL_RESULTS,
  type McpCallDetail,
  type McpCallFilters,
  type McpCallItem,
  type McpCallResult,
} from '../api/mcpCalls';
import { formatDateTime as formatLocalDateTime } from '../timeFormat';
import { getErrorMessageOr } from '../utils/errorHandler';
import DateField from './DateField';

// AssistantActivitySettings is the Settings -> Security card for issue #3351
// (ADR 0047 section 5): the signed-in user's own MCP tool-call history, newest
// first, with filters, cursor pagination and a detail dialog. The server only
// stores masked summaries (ids, counts, limits, dates, field names), and the
// dialog renders them as read-only text -- never as markup.

// Static t() calls (not a template-literal key) so the key-usage guard sees
// every key.
export function resultLabel(t: TFunction, result: McpCallResult): string {
  switch (result) {
    case 'succeeded':
      return t('assistantActivity.result.succeeded');
    case 'refused':
      return t('assistantActivity.result.refused');
    case 'invalid':
      return t('assistantActivity.result.invalid');
    case 'error':
      return t('assistantActivity.result.error');
    case 'interrupted':
      return t('assistantActivity.result.interrupted');
    default:
      return String(result);
  }
}

// Mirrors the backend's reason codes (issue #3351). A code this client does
// not know yet shows as the raw code rather than nothing.
export function reasonText(t: TFunction, code: string): string {
  switch (code) {
    case '':
      return '';
    case 'invalid_arguments':
      return t('assistantActivity.reason.invalid_arguments');
    case 'unknown_tool':
      return t('assistantActivity.reason.unknown_tool');
    case 'not_served':
      return t('assistantActivity.reason.not_served');
    case 'not_found':
      return t('assistantActivity.reason.not_found');
    case 'tool_error':
      return t('assistantActivity.reason.tool_error');
    case 'internal_error':
      return t('assistantActivity.reason.internal_error');
    case 'cancelled':
      return t('assistantActivity.reason.cancelled');
    case 'deadline_exceeded':
      return t('assistantActivity.reason.deadline_exceeded');
    case 'auth_token_scope_required':
      return t('assistantActivity.reason.auth_token_scope_required');
    case 'validation_request_failed':
      return t('assistantActivity.reason.validation_request_failed');
    case 'common_precondition_failed':
      return t('assistantActivity.reason.common_precondition_failed');
    case 'contact_uid_immutable':
      return t('assistantActivity.reason.contact_uid_immutable');
    case 'note_requires_content_or_image':
      return t('assistantActivity.reason.note_requires_content_or_image');
    case 'activity_end_before_start':
      return t('assistantActivity.reason.activity_end_before_start');
    case 'account_resource_quota_reached':
      return t('assistantActivity.reason.account_resource_quota_reached');
    case 'common_idempotency_key_too_long':
      return t('assistantActivity.reason.common_idempotency_key_too_long');
    case 'common_idempotency_key_reused':
      return t('assistantActivity.reason.common_idempotency_key_reused');
    case 'common_request_in_progress':
      return t('assistantActivity.reason.common_request_in_progress');
    case 'common_request_result_unavailable':
      return t('assistantActivity.reason.common_request_result_unavailable');
    case 'common_request_body_unreadable':
      return t('assistantActivity.reason.common_request_body_unreadable');
    default:
      return t('assistantActivity.reason.unknown', { code });
  }
}

function resultColor(result: McpCallResult): 'success' | 'warning' | 'error' | 'default' {
  switch (result) {
    case 'succeeded':
      return 'success';
    case 'refused':
    case 'invalid':
      return 'warning';
    case 'error':
      return 'error';
    default:
      return 'default';
  }
}

function credentialLabel(t: TFunction, call: McpCallItem): string {
  if (call.credential_kind === 'session') return t('assistantActivity.credentialSession');
  return call.token_name || t('assistantActivity.credentialDeleted');
}

const TOUCH_TARGET = { minHeight: 44, minWidth: 44 };

function CallDetailDialog({ callId, onClose }: { callId: number | null; onClose: () => void }) {
  const { t } = useTranslation();
  const titleId = useId();
  const [detail, setDetail] = useState<McpCallDetail | null>(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(false);

  useEffect(() => {
    if (callId === null) return;
    let cancelled = false;
    setDetail(null);
    setError('');
    setLoading(true);
    getMcpCall(callId)
      .then((d) => {
        if (!cancelled) setDetail(d);
      })
      .catch((err) => {
        if (!cancelled) setError(getErrorMessageOr(err, t('assistantActivity.detailLoadError')));
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [callId, t]);

  const renderJson = (label: string, value: Record<string, unknown>, truncated: boolean) => (
    <Box sx={{ mt: 2 }}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, flexWrap: 'wrap', mb: 0.5 }}>
        <Typography variant="subtitle2" component="h3">
          {label}
        </Typography>
        {truncated && (
          <Chip
            size="small"
            color="warning"
            variant="outlined"
            label={
              label === t('assistantActivity.params')
                ? t('assistantActivity.paramsTruncated')
                : t('assistantActivity.responseTruncated')
            }
          />
        )}
      </Box>
      {Object.keys(value).length === 0 ? (
        <Typography variant="body2" color="text.secondary">
          {t('assistantActivity.nothingRecorded')}
        </Typography>
      ) : (
        <Box
          component="pre"
          tabIndex={0}
          aria-label={label}
          sx={{
            m: 0,
            p: 1.5,
            overflow: 'auto',
            maxHeight: 280,
            fontSize: '0.8125rem',
            bgcolor: 'action.hover',
            borderRadius: 1,
            whiteSpace: 'pre-wrap',
            wordBreak: 'break-word',
          }}
        >
          {JSON.stringify(value, null, 2)}
        </Box>
      )}
    </Box>
  );

  return (
    <Dialog
      open={callId !== null}
      onClose={onClose}
      fullWidth
      maxWidth="sm"
      aria-labelledby={titleId}
    >
      <DialogTitle id={titleId}>{t('assistantActivity.detailTitle')}</DialogTitle>
      <DialogContent>
        {loading && (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 3 }}>
            <CircularProgress size={24} aria-label={t('assistantActivity.loading')} />
          </Box>
        )}
        {error && <Alert severity="error">{error}</Alert>}
        {detail && (
          <>
            <Typography variant="body2" color="text.secondary" sx={{ mb: 1 }}>
              {t('assistantActivity.detailPrivacy')}
            </Typography>
            <Box
              component="dl"
              sx={{
                m: 0,
                display: 'grid',
                gridTemplateColumns: 'max-content 1fr',
                gap: 0.5,
                columnGap: 2,
              }}
            >
              {[
                [t('assistantActivity.tool'), detail.tool],
                [t('assistantActivity.operation'), detail.operation],
                [t('assistantActivity.credential'), credentialLabel(t, detail)],
                [t('assistantActivity.result.label'), resultLabel(t, detail.result)],
                ...(detail.reason_code
                  ? [[t('assistantActivity.reason.label'), reasonText(t, detail.reason_code)]]
                  : []),
                [t('assistantActivity.when'), formatLocalDateTime(new Date(detail.created_at))],
                [
                  t('assistantActivity.duration'),
                  t('assistantActivity.durationMs', { ms: detail.duration_ms }),
                ],
                ...(detail.request_id
                  ? [[t('assistantActivity.requestId'), detail.request_id]]
                  : []),
              ].map(([k, v]) => (
                <Box key={k} sx={{ display: 'contents' }}>
                  <Typography component="dt" variant="body2" color="text.secondary">
                    {k}
                  </Typography>
                  <Typography component="dd" variant="body2" sx={{ m: 0, wordBreak: 'break-word' }}>
                    {v}
                  </Typography>
                </Box>
              ))}
            </Box>
            {renderJson(t('assistantActivity.params'), detail.params, detail.params_truncated)}
            {renderJson(
              t('assistantActivity.response'),
              detail.response,
              detail.response_truncated,
            )}
          </>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose} sx={TOUCH_TARGET}>
          {t('common.close')}
        </Button>
      </DialogActions>
    </Dialog>
  );
}

export default function AssistantActivitySettings() {
  const { t } = useTranslation();
  const [calls, setCalls] = useState<McpCallItem[]>([]);
  const [nextCursor, setNextCursor] = useState('');
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState('');
  const [openId, setOpenId] = useState<number | null>(null);

  const [tool, setTool] = useState('');
  const [result, setResult] = useState<McpCallResult | ''>('');
  const [since, setSince] = useState('');
  const [until, setUntil] = useState('');
  // The filters last applied; Load more must keep using them even while the
  // inputs hold unapplied edits.
  const applied = useRef<McpCallFilters>({});
  const requestSeq = useRef(0);

  const load = useCallback(
    async (filters: McpCallFilters) => {
      const seq = ++requestSeq.current;
      applied.current = filters;
      setLoading(true);
      setError('');
      try {
        const page = await listMcpCalls(filters);
        if (seq !== requestSeq.current) return;
        setCalls(page.items);
        setNextCursor(page.next_cursor);
      } catch (err) {
        if (seq !== requestSeq.current) return;
        setCalls([]);
        setNextCursor('');
        setError(getErrorMessageOr(err, t('assistantActivity.loadError')));
      } finally {
        if (seq === requestSeq.current) setLoading(false);
      }
    },
    [t],
  );

  useEffect(() => {
    void load({});
    // Initial load only; later loads come from Apply/Clear/Load more.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const handleApply = (e: FormEvent) => {
    e.preventDefault();
    void load({ tool: tool.trim(), result, since, until });
  };

  const handleClear = () => {
    setTool('');
    setResult('');
    setSince('');
    setUntil('');
    void load({});
  };

  const handleLoadMore = async () => {
    const seq = requestSeq.current;
    setLoadingMore(true);
    try {
      const page = await listMcpCalls({ ...applied.current, cursor: nextCursor });
      if (seq !== requestSeq.current) return;
      setCalls((prev) => [...prev, ...page.items]);
      setNextCursor(page.next_cursor);
    } catch (err) {
      setError(getErrorMessageOr(err, t('assistantActivity.loadError')));
    } finally {
      setLoadingMore(false);
    }
  };

  const filtered = Object.values(applied.current).some((v) => v !== undefined && v !== '');

  return (
    <Card sx={{ mt: 3 }}>
      <CardContent>
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1 }}>
          <SmartToyOutlinedIcon color="action" />
          <Typography variant="subtitle1" component="h2" sx={{ fontWeight: 500 }}>
            {t('assistantActivity.title')}
          </Typography>
        </Box>
        <Typography variant="body2" color="text.secondary" sx={{ mb: 2 }}>
          {t('assistantActivity.description')}
        </Typography>

        <Box
          component="form"
          onSubmit={handleApply}
          aria-label={t('assistantActivity.filters')}
          sx={{ display: 'flex', flexWrap: 'wrap', gap: 1.5, alignItems: 'flex-start', mb: 2 }}
        >
          <TextField
            size="small"
            label={t('assistantActivity.tool')}
            value={tool}
            onChange={(e) => setTool(e.target.value)}
            slotProps={{ htmlInput: { maxLength: 64 } }}
            sx={{ minWidth: 180 }}
          />
          <TextField
            select
            size="small"
            label={t('assistantActivity.result.label')}
            value={result}
            onChange={(e) => setResult(e.target.value as McpCallResult | '')}
            sx={{ minWidth: 160 }}
          >
            <MenuItem value="">{t('assistantActivity.result.all')}</MenuItem>
            {MCP_CALL_RESULTS.map((r) => (
              <MenuItem key={r} value={r}>
                {resultLabel(t, r)}
              </MenuItem>
            ))}
          </TextField>
          <DateField
            size="small"
            label={t('assistantActivity.from')}
            value={since}
            onChange={setSince}
            max={until || undefined}
          />
          <DateField
            size="small"
            label={t('assistantActivity.to')}
            value={until}
            onChange={setUntil}
            min={since || undefined}
          />
          <Button type="submit" variant="contained" sx={TOUCH_TARGET}>
            {t('assistantActivity.apply')}
          </Button>
          <Button type="button" variant="outlined" onClick={handleClear} sx={TOUCH_TARGET}>
            {t('assistantActivity.clear')}
          </Button>
        </Box>

        <Box
          role="status"
          sx={{
            position: 'absolute',
            // Literal px: sx `width: 1` means 100%, which made this live
            // region span the page and overflow Settings at 320px.
            width: '1px',
            height: '1px',
            overflow: 'hidden',
            clip: 'rect(0 0 0 0)',
            whiteSpace: 'nowrap',
          }}
        >
          {!loading && !error ? t('assistantActivity.showing', { count: calls.length }) : ''}
        </Box>

        {loading ? (
          <Box sx={{ display: 'flex', justifyContent: 'center', py: 3 }}>
            <CircularProgress size={24} aria-label={t('assistantActivity.loading')} />
          </Box>
        ) : error ? (
          <Alert severity="error">{error}</Alert>
        ) : calls.length === 0 ? (
          <Typography variant="body2" color="text.secondary">
            {filtered ? t('assistantActivity.emptyFiltered') : t('assistantActivity.empty')}
          </Typography>
        ) : (
          <>
            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small" aria-label={t('assistantActivity.title')}>
                <TableHead>
                  <TableRow>
                    <TableCell>{t('assistantActivity.when')}</TableCell>
                    <TableCell>{t('assistantActivity.tool')}</TableCell>
                    <TableCell>{t('assistantActivity.credential')}</TableCell>
                    <TableCell>{t('assistantActivity.result.label')}</TableCell>
                    <TableCell align="right">{t('assistantActivity.duration')}</TableCell>
                    <TableCell align="right">{t('assistantActivity.actions')}</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {calls.map((call) => (
                    <TableRow key={call.id}>
                      <TableCell>{formatLocalDateTime(new Date(call.created_at))}</TableCell>
                      <TableCell>{call.tool}</TableCell>
                      <TableCell>{credentialLabel(t, call)}</TableCell>
                      <TableCell>
                        <Box
                          sx={{ display: 'flex', alignItems: 'center', gap: 1, flexWrap: 'wrap' }}
                        >
                          <Chip
                            size="small"
                            color={resultColor(call.result)}
                            variant="outlined"
                            label={resultLabel(t, call.result)}
                          />
                          {call.reason_code && (
                            <Typography variant="caption" color="text.secondary">
                              {reasonText(t, call.reason_code)}
                            </Typography>
                          )}
                        </Box>
                      </TableCell>
                      <TableCell align="right">
                        {t('assistantActivity.durationMs', { ms: call.duration_ms })}
                      </TableCell>
                      <TableCell align="right">
                        <Button
                          size="small"
                          sx={TOUCH_TARGET}
                          aria-label={t('assistantActivity.viewNamed', {
                            tool: call.tool,
                            when: formatLocalDateTime(new Date(call.created_at)),
                          })}
                          onClick={() => setOpenId(call.id)}
                        >
                          {t('assistantActivity.view')}
                        </Button>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </Box>
            {nextCursor && (
              <Box sx={{ mt: 2 }}>
                <Button
                  variant="outlined"
                  sx={TOUCH_TARGET}
                  disabled={loadingMore}
                  onClick={() => void handleLoadMore()}
                >
                  {t('assistantActivity.loadMore')}
                </Button>
              </Box>
            )}
          </>
        )}
      </CardContent>
      <CallDetailDialog callId={openId} onClose={() => setOpenId(null)} />
    </Card>
  );
}
