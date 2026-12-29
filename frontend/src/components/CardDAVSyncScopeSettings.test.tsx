import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import {
  type CardDAVSyncScope,
  getCardDAVSyncScope,
  previewCardDAVSyncScope,
  putCardDAVSyncScope,
} from '../api/carddavSyncScope';
import { type Circle, listCircles } from '../api/circles';
import { ApiError } from '../api/client';
import { getHealth } from '../api/health';
import { SnackbarProvider } from '../context/SnackbarContext';
import { resetServerCapabilities } from '../hooks/useServerCapabilities';
import { UserFacingError } from '../utils/userFacingError';
import CardDAVSyncScopeSettings from './CardDAVSyncScopeSettings';

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

vi.mock('../api/health', () => ({ getHealth: vi.fn() }));
vi.mock('../api/carddavSyncScope', () => ({
  getCardDAVSyncScope: vi.fn(),
  putCardDAVSyncScope: vi.fn(),
  previewCardDAVSyncScope: vi.fn(),
}));
vi.mock('../api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/circles')>();
  return { ...actual, listCircles: vi.fn() };
});

const getHealthMock = vi.mocked(getHealth);
const getScopeMock = vi.mocked(getCardDAVSyncScope);
const putScopeMock = vi.mocked(putCardDAVSyncScope);
const previewMock = vi.mocked(previewCardDAVSyncScope);
const listCirclesMock = vi.mocked(listCircles);

const circle = (id: string, name: string): Circle => ({
  id,
  name,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
});

const allScope: CardDAVSyncScope = {
  mode: 'all',
  circle_ids: [],
  default_circle_id: null,
  updated_at: null,
  in_scope_count: 3,
  total_count: 3,
  warnings: [],
};

function renderCard() {
  return render(
    <SnackbarProvider>
      <CardDAVSyncScopeSettings />
    </SnackbarProvider>,
  );
}

beforeEach(() => {
  resetServerCapabilities();
  getHealthMock.mockReset();
  getScopeMock.mockReset();
  putScopeMock.mockReset();
  previewMock.mockReset();
  listCirclesMock.mockReset();

  getHealthMock.mockResolvedValue({
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities: ['contacts', 'carddav'],
  });
  getScopeMock.mockResolvedValue(allScope);
  listCirclesMock.mockResolvedValue({
    circles: [circle('c1', 'Family'), circle('c2', 'Work')],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
  previewMock.mockResolvedValue({
    mode: 'all',
    circle_ids: [],
    in_scope_count: 3,
    total_count: 3,
    removed_count: 0,
    warnings: [],
  });
});

test('hidden when the deployment does not advertise CardDAV', async () => {
  getHealthMock.mockResolvedValue({
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities: ['contacts'],
  });

  const { container } = renderCard();
  // Let the health answer land: the card is also empty before it does.
  await act(() => Promise.resolve());
  expect(getHealthMock).toHaveBeenCalled();
  expect(container).toBeEmptyDOMElement();
  expect(getScopeMock).not.toHaveBeenCalled();
});

test('shows the all-contacts default and live counts', async () => {
  renderCard();
  expect(await screen.findByRole('heading', { name: 'CardDAV sync scope' })).toBeInTheDocument();
  expect(await screen.findByText('3 of 3 contacts will sync.')).toBeInTheDocument();
});

test('switching to included circles saves the normalized scope', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  previewMock.mockResolvedValue({
    mode: 'include',
    circle_ids: ['c1'],
    in_scope_count: 2,
    total_count: 3,
    removed_count: 1,
    warnings: [],
  });
  putScopeMock.mockResolvedValue({
    mode: 'include',
    circle_ids: ['c1'],
    default_circle_id: 'c1',
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 2,
    total_count: 3,
    warnings: [],
  });

  renderCard();
  await screen.findByLabelText('Which contacts to sync');

  fireEvent.mouseDown(screen.getByLabelText('Which contacts to sync'));
  fireEvent.click(await screen.findByRole('option', { name: 'Only selected circles' }));

  const circlesInput = await screen.findByLabelText('Included circles');
  fireEvent.change(circlesInput, { target: { value: 'Family' } });
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));

  fireEvent.click(screen.getByRole('button', { name: 'Save sync scope' }));

  await waitFor(() =>
    expect(putScopeMock).toHaveBeenCalledWith({
      mode: 'include',
      circle_ids: ['c1'],
      default_circle_id: 'c1',
    }),
  );
  expect(confirmSpy).toHaveBeenCalledWith(
    'Saving will remove 1 contact from your devices on the next sync. Mycorrhizal keeps the record. Continue?',
  );
  expect(await screen.findByText('CardDAV sync scope saved.')).toBeInTheDocument();
  confirmSpy.mockRestore();
});

test('declining the removal confirmation does not save', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  previewMock.mockResolvedValue({
    mode: 'include',
    circle_ids: ['c1'],
    in_scope_count: 2,
    total_count: 3,
    removed_count: 1,
    warnings: [],
  });

  renderCard();
  await screen.findByLabelText('Which contacts to sync');
  fireEvent.mouseDown(screen.getByLabelText('Which contacts to sync'));
  fireEvent.click(await screen.findByRole('option', { name: 'Only selected circles' }));
  const circlesInput = await screen.findByLabelText('Included circles');
  fireEvent.change(circlesInput, { target: { value: 'Family' } });
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save sync scope' }));

  await waitFor(() => expect(confirmSpy).toHaveBeenCalled());
  expect(putScopeMock).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

test('renders the derived warnings from the server', async () => {
  getScopeMock.mockResolvedValue({
    ...allScope,
    mode: 'include',
    warnings: [
      { code: 'scope_empty', message: 'ignored server English' },
      { code: 'default_circle_missing', message: 'ignored server English' },
    ],
  });
  renderCard();
  expect(
    await screen.findByText(
      'No circles are selected, so no contacts will sync to CardDAV clients.',
    ),
  ).toBeInTheDocument();
  expect(
    screen.getByText('No default circle is set, so contacts created on a phone cannot be saved.'),
  ).toBeInTheDocument();
});

test('shows the load error and retries when the scope load fails', async () => {
  getScopeMock.mockRejectedValueOnce(new Error('boom'));
  renderCard();

  expect(await screen.findByText("Couldn't load this data")).toBeInTheDocument();
  expect(screen.getByText('Unable to load the CardDAV sync scope.')).toBeInTheDocument();
  expect(screen.getByRole('heading', { name: 'CardDAV sync scope' })).toBeInTheDocument();
  expect(screen.queryByLabelText('Which contacts to sync')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Save sync scope' })).not.toBeInTheDocument();

  let resolveScope!: (scope: CardDAVSyncScope) => void;
  getScopeMock.mockReturnValueOnce(
    new Promise((resolve) => {
      resolveScope = resolve;
    }),
  );
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));

  expect(screen.getByRole('progressbar')).toBeInTheDocument();
  await waitFor(() => expect(getScopeMock).toHaveBeenCalledTimes(2));
  // The health answer that succeeded is kept (issue #4390).
  expect(getHealthMock).toHaveBeenCalledTimes(1);

  resolveScope(allScope);
  expect(await screen.findByText('3 of 3 contacts will sync.')).toBeInTheDocument();
  expect(screen.getByLabelText('Which contacts to sync')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
});

test('shows the load error and retries when the health check fails', async () => {
  getHealthMock.mockRejectedValueOnce(new Error('boom'));
  renderCard();

  expect(await screen.findByText("Couldn't load this data")).toBeInTheDocument();
  expect(screen.getByText('Unable to load the CardDAV sync scope.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  expect(screen.queryByLabelText('Which contacts to sync')).not.toBeInTheDocument();
  expect(getScopeMock).not.toHaveBeenCalled();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));

  expect(await screen.findByText('3 of 3 contacts will sync.')).toBeInTheDocument();
  expect(getHealthMock).toHaveBeenCalledTimes(2);
});

test('stays hidden when the health answer has no capabilities', async () => {
  getHealthMock.mockResolvedValue({
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
  });
  const { container } = renderCard();
  await act(() => Promise.resolve());

  expect(getHealthMock).toHaveBeenCalled();
  expect(container).toBeEmptyDOMElement();
  expect(getScopeMock).not.toHaveBeenCalled();
});

test('renders nothing until the health answer arrives', async () => {
  let resolveHealth!: (health: Awaited<ReturnType<typeof getHealth>>) => void;
  getHealthMock.mockReturnValueOnce(
    new Promise((resolve) => {
      resolveHealth = resolve;
    }),
  );
  const { container } = renderCard();

  await waitFor(() => expect(getHealthMock).toHaveBeenCalled());
  expect(container).toBeEmptyDOMElement();

  resolveHealth({
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities: ['contacts', 'carddav'],
  });
  expect(await screen.findByRole('heading', { name: 'CardDAV sync scope' })).toBeInTheDocument();
});

test('loads settling after unmount do not update state', async () => {
  let rejectScope!: (error: Error) => void;
  getScopeMock.mockReturnValue(
    new Promise((_resolve, reject) => {
      rejectScope = reject;
    }),
  );
  const first = renderCard();
  await waitFor(() => expect(getScopeMock).toHaveBeenCalled());
  first.unmount();
  rejectScope(new Error('late failure'));

  let resolveScope!: (scope: CardDAVSyncScope) => void;
  getScopeMock.mockReset();
  getScopeMock.mockReturnValue(
    new Promise((resolve) => {
      resolveScope = resolve;
    }),
  );
  const second = renderCard();
  await waitFor(() => expect(getScopeMock).toHaveBeenCalled());
  second.unmount();
  resolveScope(allScope);

  await new Promise((resolve) => setTimeout(resolve, 0));
  expect(getScopeMock).toHaveBeenCalledTimes(1);
});

// Issue #4035: the scope loaded with the page can be stale by the time Save is
// pressed, so what gets removed comes from a preview taken at save time.
const preview = (removed: number) => ({
  mode: 'include' as const,
  circle_ids: ['c1'],
  in_scope_count: 3,
  total_count: 3,
  removed_count: removed,
  warnings: [],
});

const savedInclude: CardDAVSyncScope = {
  ...allScope,
  mode: 'include',
  circle_ids: ['c1'],
  default_circle_id: 'c1',
};

async function selectFamilyOnly() {
  renderCard();
  await screen.findByLabelText('Which contacts to sync');
  fireEvent.mouseDown(screen.getByLabelText('Which contacts to sync'));
  fireEvent.click(await screen.findByRole('option', { name: 'Only selected circles' }));
  const circlesInput = await screen.findByLabelText('Included circles');
  fireEvent.change(circlesInput, { target: { value: 'Family' } });
  fireEvent.click(await screen.findByRole('option', { name: 'Family' }));
}

async function selectAllContacts() {
  fireEvent.mouseDown(screen.getByLabelText('Which contacts to sync'));
  fireEvent.click(await screen.findByRole('option', { name: 'All contacts' }));
}

const saveButton = () => screen.getByRole('button', { name: 'Save sync scope' });

test('confirms from the removed count even when the in-scope count did not drop', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  previewMock.mockResolvedValue(preview(2));
  await selectFamilyOnly();
  fireEvent.click(saveButton());

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      'Saving will remove 2 contacts from your devices on the next sync. Mycorrhizal keeps the records. Continue?',
    ),
  );
  expect(putScopeMock).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

test('asks again when more contacts would be removed after the confirmation', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValueOnce(true).mockReturnValue(false);
  previewMock.mockResolvedValue(preview(1));
  await selectFamilyOnly();
  previewMock.mockResolvedValueOnce(preview(1)).mockResolvedValue(preview(3));
  fireEvent.click(saveButton());

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledTimes(2));
  expect(confirmSpy).toHaveBeenLastCalledWith(
    'Saving will remove 3 contacts from your devices on the next sync. Mycorrhizal keeps the records. Continue?',
  );
  expect(putScopeMock).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

test('asks once when the removal count holds after the confirmation', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  previewMock.mockResolvedValue(preview(1));
  putScopeMock.mockResolvedValue(savedInclude);
  await selectFamilyOnly();
  fireEvent.click(saveButton());

  expect(await screen.findByText('CardDAV sync scope saved.')).toBeInTheDocument();
  expect(confirmSpy).toHaveBeenCalledTimes(1);
  expect(putScopeMock).toHaveBeenCalledTimes(1);
  confirmSpy.mockRestore();
});

test.each([
  ['a network failure', new TypeError('Failed to fetch')],
  ['a server error', new ApiError('boom', 'INTERNAL_ERROR', 500)],
  ['a request timeout', new UserFacingError('Request timed out')],
])('keeps the previous selection saveable after %s on save', async (_name, failure) => {
  putScopeMock.mockRejectedValueOnce(failure).mockResolvedValue(allScope);
  await selectFamilyOnly();
  fireEvent.click(saveButton());
  await screen.findByRole('alert');

  await selectAllContacts();
  expect(saveButton()).toBeEnabled();
  fireEvent.click(saveButton());

  await waitFor(() =>
    expect(putScopeMock).toHaveBeenLastCalledWith({
      mode: 'all',
      circle_ids: [],
      default_circle_id: null,
    }),
  );
  await waitFor(() => expect(saveButton()).toBeDisabled());
});

test('a refused save still compares with the loaded scope', async () => {
  putScopeMock.mockRejectedValue(new ApiError('bad', 'VALIDATION_ERROR', 400));
  await selectFamilyOnly();
  fireEvent.click(saveButton());
  await screen.findByRole('alert');

  await selectAllContacts();
  expect(saveButton()).toBeDisabled();
});
