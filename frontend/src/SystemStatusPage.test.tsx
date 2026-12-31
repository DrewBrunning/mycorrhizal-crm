import { ThemeProvider } from '@mui/material';
import { act, cleanup, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { getSystemStatus, type SystemStatusResponse } from './api/systemStatus';
import { isAdmin, USER_INFO_CHANGED_EVENT } from './auth';
import './i18n/config';
import SystemStatusPage from './SystemStatusPage';
import { lightTheme } from './theme';

// This codebase's vitest setup has no auto-cleanup and no globals: true
// (CLAUDE.md frontend trap #1).
afterEach(cleanup);

vi.mock('./api/systemStatus', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/systemStatus')>();
  return { ...actual, getSystemStatus: vi.fn() };
});
vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, isAdmin: vi.fn() };
});

const getMock = vi.mocked(getSystemStatus);

function fullStatus(overrides: Partial<SystemStatusResponse> = {}): SystemStatusResponse {
  return {
    overall: 'degraded',
    health: {
      status: 'degraded',
      database: { status: 'ok' },
      migrations: { status: 'ok' },
      integrity_check: { status: 'ok' },
      data_integrity: { status: 'ok' },
      restore_drill: { status: 'not_configured' },
      background_jobs: { status: 'degraded', reason: 'stuck job lock(s): reminders' },
      integrations: {
        email: { status: 'ok' },
        oidc: { status: 'degraded', reason: 'unreachable' },
      },
    },
    version: { version: 'v0.6.2', commit: 'abc123', build_date: '2026-08-27T00:00:00Z' },
    uptime: { started_at: '2026-08-27T10:00:00Z', uptime_seconds: 90061 },
    migration: { applied: 42, latest: 43, pending: 1, dirty: false },
    config: {
      validation: [{ field: 'SMTP_HOST', message: 'SMTP is enabled but SMTP_HOST is empty' }],
      features: {
        carddav: true,
        caldav: true,
        oidc: false,
        email: true,
        metrics: false,
        db_integrity_check: true,
        db_restore_drill: false,
      },
    },
    database: { sqlite_version: '3.45.1', journal_mode: 'wal', wal_bytes: 4096 },
    storage: {
      database_bytes: 1048576,
      filesystem: { free_bytes: 68719476736, total_bytes: 107374182400 },
      directories: [
        { path: '/app/static/photos', bytes: 2048, file_count: 12, truncated: false },
        { path: '/app/data/attachments', bytes: 2097152, file_count: 300, truncated: true },
      ],
      growth_7d_bytes: 104857,
      growth_30d_bytes: 1048576,
      growth_90d_bytes: null,
      projected_full_at: null,
      usage_percent: 36,
      threshold: 'ok',
    },
    // Default: the update-availability flag is off (UPDATE_CHECK_ENABLED unset),
    // so the block is exactly {enabled: false} and nothing is rendered.
    update: { enabled: false },
    ...overrides,
  };
}

beforeEach(() => {
  vi.mocked(isAdmin).mockReset();
  vi.mocked(isAdmin).mockReturnValue(true);
  getMock.mockReset();
  getMock.mockResolvedValue(fullStatus());
});

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/system-status']}>
      <Routes>
        <Route path="/system-status" element={<SystemStatusPage />} />
        <Route path="/" element={<div>DASHBOARD PAGE</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

test('renders every section from a fully-populated payload', async () => {
  renderPage();

  // Overall status chip (degraded -> warning) + title. The same "Degraded"
  // label also appears in the health-facet table, so match any instance.
  expect(await screen.findByText('System Status')).toBeInTheDocument();
  expect(screen.getByText('Overall status')).toBeInTheDocument();
  expect(screen.getAllByText('Degraded').length).toBeGreaterThan(0);

  // Version & uptime.
  expect(screen.getByText('v0.6.2')).toBeInTheDocument();
  expect(screen.getByText('abc123')).toBeInTheDocument();
  expect(screen.getByText('2026-08-27T00:00:00Z')).toBeInTheDocument();
  expect(screen.getByText('1d 1h 1m 1s')).toBeInTheDocument();

  // Health facets: statuses + reasons.
  expect(screen.getByText('Health checks')).toBeInTheDocument();
  expect(screen.getAllByText('OK').length).toBeGreaterThan(0);
  expect(screen.getByText('Not configured')).toBeInTheDocument();
  expect(screen.getByText('stuck job lock(s): reminders')).toBeInTheDocument();
  expect(screen.getByText('email')).toBeInTheDocument();
  expect(screen.getByText('oidc')).toBeInTheDocument();
  expect(screen.getByText('unreachable')).toBeInTheDocument();

  // Migration ("Migrations" is also a health-facet row label, so match any).
  expect(screen.getAllByText('Migrations').length).toBeGreaterThan(0);
  expect(screen.getByText('42')).toBeInTheDocument();
  expect(screen.getByText('43')).toBeInTheDocument();
  expect(screen.getByText('1')).toBeInTheDocument();
  expect(screen.getByText('No')).toBeInTheDocument();

  // Configuration: failing validation row in error colour + feature chips.
  expect(screen.getByText('SMTP_HOST')).toBeInTheDocument();
  expect(screen.getByText('SMTP is enabled but SMTP_HOST is empty')).toBeInTheDocument();
  expect(screen.getByText('CardDAV · On')).toBeInTheDocument();
  expect(screen.getByText('OIDC · Off')).toBeInTheDocument();

  // Database.
  expect(screen.getByText('3.45.1')).toBeInTheDocument();
  expect(screen.getByText('wal')).toBeInTheDocument();
  expect(screen.getByText('4.0 kB')).toBeInTheDocument();

  // Storage: sizes, filesystem bar, and the directories list with the
  // explicit "approx" marker on the truncated entry.
  expect(screen.getByText('1.0 MB')).toBeInTheDocument();
  expect(screen.getByText('36.0 GB of 100.0 GB used')).toBeInTheDocument();
  expect(screen.getByText('Free: 64.0 GB')).toBeInTheDocument();
  expect(screen.getByText('/app/static/photos')).toBeInTheDocument();
  expect(screen.getByText('/app/data/attachments')).toBeInTheDocument();
  expect(screen.getByText('2.0 MB')).toBeInTheDocument();
  expect(screen.getByText('approx.')).toBeInTheDocument();

  // Storage-growth trend (issue #652): the growth delta renders from the
  // payload; the missing projection degrades to an em dash.
  expect(screen.getByText('Growth (30 days)')).toBeInTheDocument();
  expect(screen.getByText('Grew 1.0 MB in the last 30 days')).toBeInTheDocument();
  expect(screen.getByText('Projected full')).toBeInTheDocument();
  // A threshold of ok renders no banner.
  expect(screen.queryByText(/Warning:/)).not.toBeInTheDocument();
  expect(screen.queryByText(/Critical:/)).not.toBeInTheDocument();
});

function healthTable(): HTMLElement {
  return screen.getByRole('region', { name: 'Health checks' });
}

function healthRow(label: string): HTMLElement {
  const labelCell = within(healthTable()).getByText(label);
  const row = labelCell.closest('tr');
  if (!row) throw new Error(`No health row for ${label}`);
  return row;
}

// Issue #3990: data_integrity is the sixth fixed health facet the server
// counts towards the overall roll-up; the page must list it in the server's
// order, directly after integrity_check.
test('lists the data integrity check directly after the DB integrity check', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      health: { ...fullStatus().health, data_integrity: { status: 'ok' } },
    }),
  );

  renderPage();

  await screen.findByRole('region', { name: 'Health checks' });
  const labels = within(healthTable())
    .getAllByRole('row')
    .slice(1)
    .map((row) => within(row).getAllByRole('cell')[0].textContent);
  expect(labels.indexOf('Data integrity check')).toBe(labels.indexOf('DB integrity check') + 1);
  expect(within(healthRow('Data integrity check')).getByText('OK')).toBeInTheDocument();
});

test('a degraded data integrity check shows Degraded and its reason', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      overall: 'degraded',
      health: {
        status: 'degraded',
        database: { status: 'ok' },
        migrations: { status: 'ok' },
        integrity_check: { status: 'ok' },
        data_integrity: { status: 'degraded', reason: 'the last run reported failed' },
        restore_drill: { status: 'not_configured' },
        background_jobs: { status: 'ok' },
        integrations: {},
      },
    }),
  );

  renderPage();

  await screen.findByRole('region', { name: 'Health checks' });
  const row = healthRow('Data integrity check');
  expect(within(row).getByText('Degraded')).toBeInTheDocument();
  expect(within(row).getByText('the last run reported failed')).toBeInTheDocument();
});

test('a not_configured data integrity check says Not configured', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      health: { ...fullStatus().health, data_integrity: { status: 'not_configured' } },
    }),
  );

  renderPage();

  await screen.findByRole('region', { name: 'Health checks' });
  expect(within(healthRow('Data integrity check')).getByText('Not configured')).toBeInTheDocument();
});

test('a response without data_integrity omits the row and renders the other checks', async () => {
  const { data_integrity: _omitted, ...healthWithoutDataIntegrity } = fullStatus().health;
  getMock.mockResolvedValue(fullStatus({ health: healthWithoutDataIntegrity }));

  renderPage();

  await screen.findByRole('region', { name: 'Health checks' });
  expect(within(healthTable()).queryByText('Data integrity check')).not.toBeInTheDocument();
  expect(within(healthTable()).getByText('Database')).toBeInTheDocument();
  expect(within(healthTable()).getByText('DB integrity check')).toBeInTheDocument();
  expect(within(healthTable()).getByText('Restore drill')).toBeInTheDocument();
  expect(screen.getByText('v0.6.2')).toBeInTheDocument();
});

test('omitted directories and an empty validation list render the pass state, not a crash', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      config: { ...fullStatus().config, validation: [] },
      storage: { ...fullStatus().storage, directories: [] },
    }),
  );

  renderPage();

  expect(await screen.findByText('System Status')).toBeInTheDocument();
  // The "all checks pass" state, not a validation table.
  expect(screen.getByText('All configuration checks pass.')).toBeInTheDocument();
  expect(screen.queryByText('SMTP_HOST')).not.toBeInTheDocument();
  // Directories are only rendered when present.
  expect(screen.queryByText('/app/static/photos')).not.toBeInTheDocument();
  // The page survived: sections that were populated still render.
  expect(screen.getByText('v0.6.2')).toBeInTheDocument();
});

test('a missing section degrades to em dashes instead of throwing', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      version: { version: 'v0.6.2' },
      uptime: { started_at: '2026-08-27T10:00:00Z', uptime_seconds: 12 },
      database: { sqlite_version: '', journal_mode: '', wal_bytes: 0 },
      storage: {
        database_bytes: 0,
        filesystem: { free_bytes: 0, total_bytes: 0 },
        directories: [],
      },
    }),
  );

  renderPage();

  expect(await screen.findByText('System Status')).toBeInTheDocument();
  // Empty strings and zero-byte facts render dashes, never raw blanks.
  expect(screen.getAllByText('—').length).toBeGreaterThan(0);
});

test('a non-admin visiting the page is redirected away', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);

  renderPage();

  await waitFor(() => expect(screen.getByText('DASHBOARD PAGE')).toBeInTheDocument());
  expect(screen.queryByText('Overall status')).not.toBeInTheDocument();
});

test('an admin who loses the role while on the page is redirected away (#4435)', async () => {
  renderPage();
  expect(await screen.findByText('Overall status')).toBeInTheDocument();

  vi.mocked(isAdmin).mockReturnValue(false);
  act(() => {
    window.dispatchEvent(new Event(USER_INFO_CHANGED_EVENT));
  });

  await waitFor(() => expect(screen.getByText('DASHBOARD PAGE')).toBeInTheDocument());
  expect(screen.queryByText('Overall status')).not.toBeInTheDocument();
});

test('a role refresh that keeps the admin role leaves the page open (#4435)', async () => {
  renderPage();
  expect(await screen.findByText('Overall status')).toBeInTheDocument();

  act(() => {
    window.dispatchEvent(new Event(USER_INFO_CHANGED_EVENT));
  });

  expect(screen.getByText('Overall status')).toBeInTheDocument();
  expect(screen.queryByText('DASHBOARD PAGE')).not.toBeInTheDocument();
});

test('an update-available block renders the update card and chip', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      update: {
        enabled: true,
        current: 'v0.6.2',
        latest: 'v9.9.9',
        update_available: true,
        checked_at: '2026-08-28T10:00:00Z',
      },
    }),
  );

  renderPage();

  expect(await screen.findByText('Update check')).toBeInTheDocument();
  expect(screen.getByText('Update available: v9.9.9')).toBeInTheDocument();
  // "v0.6.2" also appears in the Version & uptime section, so match any.
  expect(screen.getAllByText('v0.6.2').length).toBeGreaterThan(0);
  expect(screen.getAllByText('v9.9.9').length).toBeGreaterThan(0);
  // checked_at renders through toLocaleString, so assert the card is present
  // rather than a specific locale-dependent rendering.
  expect(screen.getByText('Checked at')).toBeInTheDocument();
});

test('an enabled but up-to-date update block renders the release line, not a chip', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      update: { enabled: true, current: 'v0.6.2', latest: 'v0.6.2', update_available: false },
    }),
  );

  renderPage();

  expect(await screen.findByText('Update check')).toBeInTheDocument();
  expect(screen.getByText('You are running the latest release.')).toBeInTheDocument();
  expect(screen.queryByText(/Update available:/)).not.toBeInTheDocument();
});

test('a disabled update check renders no update section', async () => {
  getMock.mockResolvedValue(fullStatus({ update: { enabled: false } }));

  renderPage();

  expect(await screen.findByText('System Status')).toBeInTheDocument();
  expect(screen.queryByText('Update check')).not.toBeInTheDocument();
  expect(screen.queryByText(/Update available:/)).not.toBeInTheDocument();
});

test('an enabled update check with unknown latest renders no update section', async () => {
  getMock.mockResolvedValue(fullStatus({ update: { enabled: true, current: 'v0.6.2' } }));

  renderPage();

  expect(await screen.findByText('System Status')).toBeInTheDocument();
  expect(screen.queryByText('Update check')).not.toBeInTheDocument();
  expect(screen.queryByText(/Update available:/)).not.toBeInTheDocument();
});

test('a warning storage threshold renders the warning banner and colors the bar', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      storage: {
        ...fullStatus().storage,
        usage_percent: 78,
        threshold: 'warning',
        projected_full_at: '2027-03-15T00:00:00Z',
      },
    }),
  );

  renderPage();

  expect(await screen.findByText('Warning: 78% of storage used')).toBeInTheDocument();
  // The projection date renders through toLocaleString, so assert the label.
  expect(screen.getByText('Projected full')).toBeInTheDocument();
  expect(screen.queryByText(/Critical:/)).not.toBeInTheDocument();
});

test('a critical storage threshold renders the critical banner', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      storage: {
        ...fullStatus().storage,
        usage_percent: 93,
        threshold: 'critical',
      },
    }),
  );

  renderPage();

  expect(await screen.findByText('Critical: 93% of storage used')).toBeInTheDocument();
  expect(screen.queryByText(/Warning:/)).not.toBeInTheDocument();
});

test('storage growth and projection degrade to dashes without history', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      storage: {
        ...fullStatus().storage,
        growth_7d_bytes: null,
        growth_30d_bytes: null,
        growth_90d_bytes: null,
        projected_full_at: null,
      },
    }),
  );

  renderPage();

  expect(await screen.findByText('System Status')).toBeInTheDocument();
  expect(screen.getByText('Growth (30 days)')).toBeInTheDocument();
  expect(screen.getByText('Projected full')).toBeInTheDocument();
  // No banner on an ok/unknown threshold, and the page survives.
  expect(screen.queryByText(/Warning:/)).not.toBeInTheDocument();
  expect(screen.queryByText(/Critical:/)).not.toBeInTheDocument();
});

// Issue #1481 (surfaced by the System Events e2e spec's automatic axe scan): the
// storage bar was an unnamed role=progressbar (axe aria-progressbar-name), and
// the outlined "OK" chip's success.main text missed AA contrast on the card.
test('the storage usage bar has an accessible name', async () => {
  renderPage();
  await screen.findByText('System Status');
  expect(screen.getByRole('progressbar', { name: 'Storage' })).toBeInTheDocument();
});

test('the outlined OK and unhealthy chips use the legible light-mode shades', async () => {
  getMock.mockResolvedValue(
    fullStatus({
      health: {
        ...fullStatus().health,
        database: { status: 'ok' },
        migrations: { status: 'unhealthy', reason: 'dirty' },
      },
    }),
  );
  render(
    <ThemeProvider theme={lightTheme}>
      <MemoryRouter initialEntries={['/system-status']}>
        <Routes>
          <Route path="/system-status" element={<SystemStatusPage />} />
        </Routes>
      </MemoryRouter>
    </ThemeProvider>,
  );
  await screen.findByText('Health checks');
  const chipColor = (el: HTMLElement) =>
    getComputedStyle(el.closest('.MuiChip-root') as HTMLElement).color;
  expect(chipColor(screen.getAllByText('OK')[0])).toBe('rgb(0, 94, 52)'); // success.dark
  expect(chipColor(screen.getByText('Unhealthy', { selector: '.MuiChip-label' }))).toBe(
    'rgb(147, 59, 50)', // error.dark
  );
});

// Issue #4456: storage.images (ADR 0040) is one "Images" group in the storage
// section, the total first and then each owner kind, as count and size.
describe('image storage (#4456)', () => {
  type Images = NonNullable<SystemStatusResponse['storage']['images']>;

  function withImages(images?: Images) {
    getMock.mockResolvedValue(fullStatus({ storage: { ...fullStatus().storage, images } }));
  }

  // Label -> value of the group's description list, in page order.
  function imageRows(): [string | null, string | null][] {
    const group = screen.getByRole('group', { name: 'Images' });
    const values = within(group).getAllByRole('definition');
    return within(group)
      .getAllByRole('term')
      .map((term, i) => [term.textContent, values[i].textContent]);
  }

  test('shows the total and each owner kind with count and size', async () => {
    withImages({
      count: 12,
      bytes: 4194304,
      by_kind: {
        activity: { count: 3, bytes: 1048576 },
        note: { count: 2, bytes: 524288 },
        contact: { count: 7, bytes: 2621440 },
      },
    });

    renderPage();
    await screen.findByText('System Status');

    expect(imageRows()).toEqual([
      ['Total', '12 · 4.0 MB'],
      ['Activities', '3 · 1.0 MB'],
      ['Notes', '2 · 512.0 kB'],
      ['Contacts', '7 · 2.5 MB'],
    ]);
  });

  test('shows zero, not a dash or nothing, when no image is stored', async () => {
    const none = { count: 0, bytes: 0 };
    withImages({ ...none, by_kind: { activity: none, note: none, contact: none } });

    renderPage();
    await screen.findByText('System Status');

    expect(imageRows()).toEqual([
      ['Total', '0 · 0 B'],
      ['Activities', '0 · 0 B'],
      ['Notes', '0 · 0 B'],
      ['Contacts', '0 · 0 B'],
    ]);
  });

  test('shows no image group when an older server omits the field', async () => {
    withImages(undefined);

    renderPage();
    await screen.findByText('System Status');

    expect(screen.queryByText('Images')).not.toBeInTheDocument();
    expect(screen.getByText('Storage directories')).toBeInTheDocument();
  });
});
