import RefreshIcon from '@mui/icons-material/Refresh';
import {
  Box,
  Button,
  Chip,
  LinearProgress,
  Paper,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Typography,
} from '@mui/material';
import { Fragment, type ReactNode, useEffect, useId } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router';
import {
  type HealthCheckDetail,
  type OverallStatus,
  SYSTEM_STATUS_FEATURE_KEYS,
  type SystemStatusResponse,
} from './api/systemStatus';
import { ListSkeleton } from './components/LoadingSkeletons';
import PageHeader from './components/PageHeader';
import { useDocumentTitle } from './hooks/useDocumentTitle';
import { useSystemStatus } from './hooks/useSystemStatus';
import { useUserIsAdmin } from './hooks/useUserIsAdmin';
import { formatDateTime as formatLocalDateTime } from './timeFormat';
import { statusTextColor } from './utils/statusText';

// Overall roll-up (healthy | degraded | unhealthy) — healthy reads success,
// degraded reads warning, unhealthy reads error. Same idiom as the
// SEVERITY_COLORS map in SystemEventsPage.
const OVERALL_COLORS: Record<OverallStatus, 'success' | 'warning' | 'error'> = {
  healthy: 'success',
  degraded: 'warning',
  unhealthy: 'error',
};

// Per-facet deep-health statuses (ok | degraded | unhealthy | not_configured).
const CHECK_COLORS: Record<string, 'success' | 'warning' | 'error' | 'default'> = {
  ok: 'success',
  degraded: 'warning',
  unhealthy: 'error',
  not_configured: 'default',
};

// Every value on this page degrades to an em dash when its section is missing
// or null — the same rule as BuildVersionCard. A broken facet must never take
// the page down.
function dash(value: unknown): string {
  if (value == null || value === '') return '—';
  return String(value);
}

function formatBytes(bytes?: number): string {
  if (bytes == null) return '—';
  if (bytes < 1024) return `${bytes} B`;
  const units = ['kB', 'MB', 'GB', 'TB'];
  let value = bytes / 1024;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit += 1;
  }
  return `${value.toFixed(1)} ${units[unit]}`;
}

function formatUptime(seconds?: number): string {
  if (seconds == null) return '—';
  const d = Math.floor(seconds / 86400);
  const h = Math.floor((seconds % 86400) / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = Math.floor(seconds % 60);
  const parts: string[] = [];
  if (d > 0) parts.push(`${d}d`);
  if (h > 0 || d > 0) parts.push(`${h}h`);
  if (m > 0 || d > 0) parts.push(`${m}m`);
  parts.push(`${s}s`);
  return parts.join(' ');
}

function formatDateTime(iso?: string): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return formatLocalDateTime(date);
}

// SystemStatusPage — the admin "System status" surface (issue #649): the
// composite operational picture behind GET /admin/system-status. Admin-only,
// read-only. This is the counterpart to the /system-events timeline: that page
// is the "what happened" history, this one is the "what is it like right now"
// snapshot.
export default function SystemStatusPage() {
  const { t } = useTranslation();
  useDocumentTitle(t('nav.systemStatus'));
  const navigate = useNavigate();

  // Self-guard, exactly as UsersPage does: defence in depth behind App's route
  // guard, which keeps a non-admin from mounting this page at all (#4435).
  const userIsAdmin = useUserIsAdmin();
  useEffect(() => {
    if (!userIsAdmin) {
      void navigate('/');
    }
  }, [navigate, userIsAdmin]);

  const { data, loading, error, refresh } = useSystemStatus();

  return (
    <Box sx={{ maxWidth: 1200, mx: 'auto', mt: 2, p: 2 }}>
      <PageHeader title={t('systemStatus.title')} />
      <Typography
        variant="body2"
        sx={{
          color: 'text.secondary',
          mb: 2,
        }}
      >
        {t('systemStatus.description')}
      </Typography>

      {error && (
        <Paper sx={{ p: 2, mb: 2 }}>
          <Typography color="error">{error}</Typography>
        </Paper>
      )}

      {loading && !data ? (
        <ListSkeleton count={6} />
      ) : data ? (
        <Snapshot status={data} onRefresh={() => void refresh()} loading={loading} />
      ) : null}
    </Box>
  );
}

function Snapshot({
  status,
  onRefresh,
  loading,
}: {
  status: SystemStatusResponse;
  onRefresh: () => void;
  loading: boolean;
}) {
  const { t } = useTranslation();
  return (
    <>
      <Paper sx={{ p: 1.5, mb: 2 }}>
        <PageHeader
          sx={{ mb: 0 }}
          leading={
            <>
              <Typography variant="subtitle1" component="h2">
                {t('systemStatus.overall')}
              </Typography>
              <Chip
                size="small"
                color={OVERALL_COLORS[status.overall]}
                label={t(`systemStatus.status.${status.overall}`)}
              />
            </>
          }
          actions={
            <Button size="small" startIcon={<RefreshIcon />} onClick={onRefresh} disabled={loading}>
              {t('systemStatus.refresh')}
            </Button>
          }
        />
      </Paper>

      <VersionUptimeCard status={status} />
      <UpdateCard status={status} />
      <HealthChecksCard status={status} />
      <MigrationCard status={status} />
      <ConfigCard status={status} />
      <DatabaseCard status={status} />
      <StorageCard status={status} />
    </>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <Paper sx={{ p: 1.5, mb: 2 }}>
      <Typography variant="subtitle1" component="h2" sx={{ mb: 1 }}>
        {title}
      </Typography>
      {children}
    </Paper>
  );
}

function DetailGrid({ rows }: { rows: [string, string, boolean?][] }) {
  return (
    <Box
      component="dl"
      sx={{ display: 'grid', gridTemplateColumns: 'max-content 1fr', gap: 1, m: 0 }}
    >
      {rows.map(([label, value, userContent]) => (
        <Fragment key={label}>
          <Typography
            component="dt"
            variant="body2"
            sx={{
              color: 'text.secondary',
              fontWeight: 600,
              pr: 2,
            }}
          >
            {label}
          </Typography>
          <Typography
            component="dd"
            variant="body2"
            sx={{ m: 0, wordBreak: 'break-word' }}
            data-user-content={userContent ? true : undefined}
          >
            {value}
          </Typography>
        </Fragment>
      ))}
    </Box>
  );
}

function VersionUptimeCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const version = status.version;
  return (
    <Section title={t('systemStatus.version.title')}>
      <DetailGrid
        rows={[
          [t('systemStatus.version.version'), dash(version?.version), true],
          [t('systemStatus.version.commit'), dash(version?.commit), true],
          [t('systemStatus.version.buildDate'), dash(version?.build_date), true],
          [t('systemStatus.version.startedAt'), formatDateTime(status.uptime?.started_at)],
          [t('systemStatus.version.uptime'), formatUptime(status.uptime?.uptime_seconds)],
        ]}
      />
    </Section>
  );
}

// UpdateCard renders the opt-in update-availability block (issue #650). It is
// entirely absent when the flag is off or the latest release is unknown —
// the same "informational, render nothing / a dash" rule BuildVersionCard
// follows. Only when a real comparison exists does the card appear, with an
// explicit "Update available" chip when one is found.
function UpdateCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const update = status.update;
  if (!update?.enabled || !update.latest) return null;

  return (
    <Section title={t('systemStatus.update.title')}>
      {update.update_available ? (
        <Chip
          color="primary"
          label={t('systemStatus.update.available', { version: update.latest })}
        />
      ) : (
        <Typography
          variant="body2"
          sx={{
            color: 'text.secondary',
          }}
        >
          {t('systemStatus.update.upToDate')}
        </Typography>
      )}
      <Box sx={{ mt: 1 }}>
        <DetailGrid
          rows={[
            [t('systemStatus.update.current'), dash(update.current), true],
            [t('systemStatus.update.latest'), dash(update.latest), true],
            [t('systemStatus.update.checkedAt'), formatDateTime(update.checked_at ?? undefined)],
          ]}
        />
      </Box>
    </Section>
  );
}

function HealthChecksCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const health = status.health;

  const facets: { key: string; label: string; detail: HealthCheckDetail }[] = [];
  const fixedFacets = [
    'database',
    'migrations',
    'integrity_check',
    'data_integrity',
    'restore_drill',
  ] as const;
  for (const facet of fixedFacets) {
    const detail = health?.[facet];
    if (detail) {
      facets.push({
        key: facet,
        label: t(`systemStatus.health.facets.${facet}`),
        detail,
      });
    }
  }
  if (health?.background_jobs) {
    facets.push({
      key: 'background_jobs',
      label: t('systemStatus.health.facets.background_jobs'),
      detail: health.background_jobs,
    });
  }
  if (health?.integrations) {
    for (const [name, detail] of Object.entries(health.integrations)) {
      facets.push({ key: `integrations.${name}`, label: name, detail });
    }
  }

  return (
    <Section title={t('systemStatus.health.title')}>
      <Typography
        variant="body2"
        sx={{
          color: 'text.secondary',
          mb: 1,
        }}
      >
        {t('systemStatus.health.description')}
      </Typography>
      {facets.length === 0 ? (
        <Typography variant="body2">{t('common.none')}</Typography>
      ) : (
        <TableContainer
          component={Paper}
          variant="outlined"
          tabIndex={0}
          role="region"
          aria-label={t('systemStatus.health.title')}
        >
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>{t('systemStatus.health.facet')}</TableCell>
                <TableCell>{t('systemStatus.health.status')}</TableCell>
                <TableCell>{t('systemStatus.health.reason')}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {facets.map((f) => (
                <TableRow key={f.key}>
                  <TableCell sx={{ overflowWrap: 'anywhere' }} data-user-content>
                    {f.label}
                  </TableCell>
                  <TableCell>
                    <Chip
                      size="small"
                      variant="outlined"
                      color={CHECK_COLORS[f.detail.status] ?? 'default'}
                      sx={
                        f.detail.status === 'ok' || f.detail.status === 'unhealthy'
                          ? {
                              color: statusTextColor(
                                f.detail.status === 'ok' ? 'success' : 'error',
                              ),
                            }
                          : undefined
                      }
                      label={t(`systemStatus.status.${f.detail.status}`)}
                    />
                  </TableCell>
                  <TableCell sx={{ overflowWrap: 'anywhere' }} data-user-content>
                    {f.detail.reason ? f.detail.reason : '—'}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </Section>
  );
}

function MigrationCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const migration = status.migration;
  return (
    <Section title={t('systemStatus.migration.title')}>
      <DetailGrid
        rows={[
          [t('systemStatus.migration.applied'), dash(migration?.applied), true],
          [t('systemStatus.migration.latest'), dash(migration?.latest), true],
          [t('systemStatus.migration.pending'), dash(migration?.pending), true],
          [
            t('systemStatus.migration.dirty'),
            migration?.dirty == null
              ? '—'
              : migration.dirty
                ? t('systemStatus.migration.dirtyYes')
                : t('systemStatus.migration.dirtyNo'),
          ],
        ]}
      />
    </Section>
  );
}

function ConfigCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const config = status.config;
  const validation = config?.validation ?? [];
  const features = config?.features;

  return (
    <Section title={t('systemStatus.config.title')}>
      <Typography
        variant="body2"
        sx={{
          color: 'text.secondary',
          mb: 1,
        }}
      >
        {t('systemStatus.config.validationTitle')}
      </Typography>

      {validation.length === 0 ? (
        <Typography variant="body2" sx={{ mb: 1.5 }}>
          {t('systemStatus.config.validationPass')}
        </Typography>
      ) : (
        <TableContainer
          component={Paper}
          variant="outlined"
          sx={{ mb: 1.5 }}
          tabIndex={0}
          role="region"
          aria-label={t('systemStatus.config.title')}
        >
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell>{t('systemStatus.config.field')}</TableCell>
                <TableCell>{t('systemStatus.config.message')}</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {validation.map((v) => (
                <TableRow key={`${v.field}-${v.message}`}>
                  <TableCell sx={{ overflowWrap: 'anywhere' }} data-user-content>
                    {v.field}
                  </TableCell>
                  <TableCell sx={{ overflowWrap: 'anywhere' }} data-user-content>
                    <Typography color="error">{v.message}</Typography>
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
          mb: 0.5,
        }}
      >
        {t('systemStatus.config.features')}
      </Typography>
      {features ? (
        <Box
          sx={{
            display: 'flex',
            gap: 1,
            flexWrap: 'wrap',
          }}
        >
          {SYSTEM_STATUS_FEATURE_KEYS.map((key) => (
            <Chip
              key={key}
              size="small"
              color={features[key] ? 'primary' : 'default'}
              variant={features[key] ? 'filled' : 'outlined'}
              label={`${t(`systemStatus.features.${key}`)} · ${
                features[key] ? t('systemStatus.feature.on') : t('systemStatus.feature.off')
              }`}
            />
          ))}
        </Box>
      ) : (
        <Typography variant="body2">{t('common.none')}</Typography>
      )}
    </Section>
  );
}

function DatabaseCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const database = status.database;
  return (
    <Section title={t('systemStatus.database.title')}>
      <DetailGrid
        rows={[
          [t('systemStatus.database.sqliteVersion'), dash(database?.sqlite_version), true],
          [t('systemStatus.database.journalMode'), dash(database?.journal_mode), true],
          [t('systemStatus.database.walBytes'), formatBytes(database?.wal_bytes)],
        ]}
      />
    </Section>
  );
}

// Gallery image storage (ADR 0040): the total, then each owner kind. Absent on
// servers older than v1.10, where the whole group is left out.
function ImageStorageGroup({
  images,
}: {
  images: NonNullable<SystemStatusResponse['storage']['images']>;
}) {
  const { t } = useTranslation();
  const titleId = useId();
  const usage = ({ count, bytes }: { count: number; bytes: number }) =>
    `${count} · ${formatBytes(bytes)}`;
  return (
    <Box role="group" aria-labelledby={titleId} sx={{ mt: 1.5 }}>
      <Typography id={titleId} variant="body2" sx={{ color: 'text.secondary', mb: 0.5 }}>
        {t('systemStatus.storage.images')}
      </Typography>
      <DetailGrid
        rows={[
          [t('systemStatus.storage.imagesTotal'), usage(images)],
          [t('systemStatus.storage.imagesActivity'), usage(images.by_kind.activity)],
          [t('systemStatus.storage.imagesNote'), usage(images.by_kind.note)],
          [t('systemStatus.storage.imagesContact'), usage(images.by_kind.contact)],
        ]}
      />
    </Box>
  );
}

function StorageCard({ status }: { status: SystemStatusResponse }) {
  const { t } = useTranslation();
  const storage = status.storage;
  const filesystem = storage?.filesystem;
  const total = filesystem?.total_bytes;
  const free = filesystem?.free_bytes;
  const used = total != null && free != null ? total - free : null;
  const usedPct = used != null && total != null && total > 0 ? (used / total) * 100 : null;
  const directories = storage?.directories ?? [];

  // Storage-growth trend (issue #652): the threshold banner colour and the
  // growth / projection line both render em dashes when there is no history.
  const threshold = storage?.threshold ?? 'ok';
  const thresholdColor =
    threshold === 'critical' ? 'error' : threshold === 'warning' ? 'warning' : 'success';

  const growth30 = storage?.growth_30d_bytes ?? null;
  const projectedFull = storage?.projected_full_at ?? null;
  const usage = storage?.usage_percent ?? null;

  return (
    <Section title={t('systemStatus.storage.title')}>
      {threshold !== 'ok' && usage != null && (
        <Chip
          size="small"
          color={thresholdColor}
          label={
            threshold === 'critical'
              ? t('systemStatus.storage.thresholdCritical', { percent: usage })
              : t('systemStatus.storage.thresholdWarning', { percent: usage })
          }
          sx={{ mb: 1 }}
        />
      )}

      <DetailGrid
        rows={[
          [t('systemStatus.storage.databaseSize'), formatBytes(storage?.database_bytes)],
          [
            t('systemStatus.storage.filesystem'),
            used != null && total != null
              ? t('systemStatus.storage.usedOf', {
                  used: formatBytes(used),
                  total: formatBytes(total),
                })
              : '—',
          ],
          [
            t('systemStatus.storage.growth30d'),
            growth30 != null
              ? t('systemStatus.storage.grew', { bytes: formatBytes(growth30) })
              : '—',
          ],
          [
            t('systemStatus.storage.projectedFull'),
            projectedFull ? formatDateTime(projectedFull) : '—',
          ],
        ]}
      />

      {usedPct != null && (
        <Box sx={{ mt: 1.5, mb: 0.5 }}>
          <LinearProgress
            variant="determinate"
            value={Math.min(100, usedPct)}
            aria-label={t('systemStatus.storage.title')}
            color={thresholdColor}
            sx={{ borderRadius: 1, height: 8 }}
          />
        </Box>
      )}
      {free != null && (
        <Typography
          variant="caption"
          sx={{
            color: 'text.secondary',
          }}
        >
          {t('systemStatus.storage.free')}: {formatBytes(free)}
        </Typography>
      )}

      {storage?.images && <ImageStorageGroup images={storage.images} />}

      {directories.length > 0 && (
        <Box sx={{ mt: 1.5 }}>
          <Typography
            variant="body2"
            sx={{
              color: 'text.secondary',
              mb: 0.5,
            }}
          >
            {t('systemStatus.storage.directories')}
          </Typography>
          <TableContainer
            component={Paper}
            variant="outlined"
            tabIndex={0}
            role="region"
            aria-label={t('systemStatus.storage.title')}
          >
            <Table size="small">
              <TableHead>
                <TableRow>
                  <TableCell>{t('systemStatus.storage.path')}</TableCell>
                  <TableCell align="right">{t('systemStatus.storage.size')}</TableCell>
                  <TableCell align="right">{t('systemStatus.storage.files')}</TableCell>
                </TableRow>
              </TableHead>
              <TableBody>
                {directories.map((dir) => (
                  <TableRow key={dir.path}>
                    <TableCell sx={{ overflowWrap: 'anywhere' }} data-user-content>
                      {dir.path}
                    </TableCell>
                    <TableCell align="right">
                      <Box
                        component="span"
                        sx={{
                          display: 'inline-flex',
                          alignItems: 'center',
                        }}
                      >
                        {formatBytes(dir.bytes)}
                        {dir.truncated && (
                          <Typography
                            component="span"
                            variant="caption"
                            sx={{
                              color: 'text.secondary',
                              ml: 0.5,
                            }}
                          >
                            {t('systemStatus.storage.approx')}
                          </Typography>
                        )}
                      </Box>
                    </TableCell>
                    <TableCell align="right">{dash(dir.file_count)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </TableContainer>
        </Box>
      )}
    </Section>
  );
}
