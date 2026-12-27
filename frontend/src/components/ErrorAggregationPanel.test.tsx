import { ThemeProvider } from '@mui/material';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { type ErrorBucket, getErrorAggregation } from '../api/errorAggregation';
import i18n from '../i18n/config';
import { lightTheme } from '../theme';
import ErrorAggregationPanel from './ErrorAggregationPanel';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('../api/errorAggregation', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/errorAggregation')>();
  return { ...actual, getErrorAggregation: vi.fn() };
});

function bucket(overrides: Partial<ErrorBucket> = {}): ErrorBucket {
  return {
    component: 'contact_sync',
    cause: 'carddav authentication failed (http <n>)',
    sample_error: 'CardDAV authentication failed (HTTP 401)',
    event_types: ['sync_failed'],
    count: 17,
    recurring: true,
    first_seen: '2026-08-27T09:00:00Z',
    last_seen: '2026-08-27T11:30:00Z',
    event_ids: [1, 2, 3],
    event_ids_truncated: false,
    ...overrides,
  };
}

function resp(buckets: ErrorBucket[]) {
  return {
    window_hours: 24,
    since: '2026-08-26T12:00:00Z',
    until: '2026-08-27T12:00:00Z',
    total_events: buckets.reduce((n, b) => n + b.count, 0),
    buckets,
  };
}

beforeEach(() => {
  vi.mocked(getErrorAggregation).mockReset();
});

test('renders one row per cause with its count and sample error', async () => {
  vi.mocked(getErrorAggregation).mockResolvedValue(
    resp([
      bucket(),
      bucket({
        component: 'notification',
        cause: 'smtp timeout',
        sample_error: 'SMTP timeout',
        event_types: ['notification_failed'],
        count: 1,
        recurring: false,
        event_ids: [9],
      }),
    ]),
  );

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);

  await waitFor(() => expect(getErrorAggregation).toHaveBeenCalled());
  expect(screen.getByText('CardDAV authentication failed (HTTP 401)')).toBeInTheDocument();
  expect(screen.getByText('SMTP timeout')).toBeInTheDocument();
  expect(screen.getByText('17')).toBeInTheDocument();
  // The recurring one is badged; the single transient one is not.
  expect(screen.getByText('Recurring')).toBeInTheDocument();
});

test('"View N events" hands the bucket\'s exact ids to the parent', async () => {
  const onViewEvents = vi.fn();
  vi.mocked(getErrorAggregation).mockResolvedValue(
    resp([bucket({ event_ids: [11, 12, 13], count: 3 })]),
  );

  render(<ErrorAggregationPanel onViewEvents={onViewEvents} />);

  fireEvent.click(await screen.findByRole('button', { name: 'View 3 events' }));
  expect(onViewEvents).toHaveBeenCalledWith([11, 12, 13]);
});

test('shows the empty state when there are no buckets', async () => {
  vi.mocked(getErrorAggregation).mockResolvedValue(resp([]));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);

  await waitFor(() =>
    expect(screen.getByText(/No repeated errors in the last 24h\./)).toBeInTheDocument(),
  );
});

// Issue #4127: the empty copy is only true once a load has succeeded with no
// buckets — not while the first request is pending or after it fails.
test('shows a labelled loading indicator, not the empty state, while the request is pending', () => {
  vi.mocked(getErrorAggregation).mockReturnValue(new Promise<never>(() => {}));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);

  expect(screen.getByRole('progressbar', { name: i18n.t('common.loading') })).toBeInTheDocument();
  expect(screen.queryByText(/No repeated errors in the last 24h\./)).not.toBeInTheDocument();
});

test('a failed load shows the shared error with Retry and not the empty state', async () => {
  vi.mocked(getErrorAggregation).mockRejectedValue(new Error('boom'));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);

  const retry = await screen.findByRole('button', { name: i18n.t('common.retry') });
  expect(screen.getByRole('alert')).toHaveTextContent(i18n.t('common.loadFailed'));
  expect(screen.queryByText(/No repeated errors in the last 24h\./)).not.toBeInTheDocument();

  fireEvent.click(retry);
  await waitFor(() => expect(getErrorAggregation).toHaveBeenCalledTimes(2));
});

test('a failed refresh keeps earlier buckets visible below the shared error', async () => {
  vi.mocked(getErrorAggregation)
    .mockResolvedValueOnce(resp([bucket()]))
    .mockRejectedValueOnce(new Error('boom'));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);
  await screen.findByText('CardDAV authentication failed (HTTP 401)');

  fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));

  expect(await screen.findByRole('button', { name: i18n.t('common.retry') })).toBeInTheDocument();
  expect(screen.getByRole('alert')).toHaveTextContent(i18n.t('common.loadFailed'));
  expect(screen.getByText('CardDAV authentication failed (HTTP 401)')).toBeInTheDocument();
});

test('a refresh with earlier buckets on screen keeps them visible while pending', async () => {
  vi.mocked(getErrorAggregation)
    .mockResolvedValueOnce(resp([bucket()]))
    .mockReturnValueOnce(new Promise<never>(() => {}));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);
  await screen.findByText('CardDAV authentication failed (HTTP 401)');

  fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
  await waitFor(() => expect(getErrorAggregation).toHaveBeenCalledTimes(2));

  expect(screen.getByText('CardDAV authentication failed (HTTP 401)')).toBeInTheDocument();
  expect(screen.queryByRole('progressbar')).not.toBeInTheDocument();
});

// Issue #1481: error text on a hovered row sits on a darker tint, where
// error.main drops under AA (4.34:1). The bucket text, count and the
// "Recurring" chip use error.dark in the light theme.
test('recurring-bucket error text uses the legible light-mode error shade', async () => {
  vi.mocked(getErrorAggregation).mockResolvedValue(resp([bucket()]));
  render(
    <ThemeProvider theme={lightTheme}>
      <ErrorAggregationPanel onViewEvents={() => {}} />
    </ThemeProvider>,
  );
  const sample = await screen.findByText('CardDAV authentication failed (HTTP 401)');
  expect(getComputedStyle(sample).color).toBe('rgb(147, 59, 50)');
  expect(getComputedStyle(screen.getByText('17')).color).toBe('rgb(147, 59, 50)');
  expect(
    getComputedStyle(screen.getByText('Recurring').closest('.MuiChip-root') as HTMLElement).color,
  ).toBe('rgb(147, 59, 50)');
});

test('the header Refresh button refetches the aggregation', async () => {
  vi.mocked(getErrorAggregation).mockResolvedValue(resp([]));

  render(<ErrorAggregationPanel onViewEvents={vi.fn()} />);
  await waitFor(() => expect(getErrorAggregation).toHaveBeenCalledTimes(1));

  fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
  await waitFor(() => expect(getErrorAggregation).toHaveBeenCalledTimes(2));
});
