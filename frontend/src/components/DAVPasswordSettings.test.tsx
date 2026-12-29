import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { getCurrentUser } from '../api/admin';
import { getHealth, type HealthResponse } from '../api/health';
import { getTwoFactorStatus, updateDAVPasswordPolicy } from '../api/users';
import { listPasskeys } from '../api/webauthn';
import { SnackbarProvider } from '../context/SnackbarContext';
import { resetServerCapabilities } from '../hooks/useServerCapabilities';
import DAVPasswordSettings from './DAVPasswordSettings';

vi.mock('../api/health', () => ({ getHealth: vi.fn() }));
vi.mock('../api/admin', () => ({ getCurrentUser: vi.fn() }));
vi.mock('../api/users', () => ({
  getTwoFactorStatus: vi.fn(),
  updateDAVPasswordPolicy: vi.fn(),
}));
vi.mock('../api/webauthn', () => ({ listPasskeys: vi.fn() }));

function health(capabilities?: string[]): HealthResponse {
  return {
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities,
  };
}

beforeEach(() => {
  resetServerCapabilities();
  vi.mocked(getHealth).mockReset();
  vi.mocked(getHealth).mockResolvedValue(health(['carddav', 'caldav']));
  vi.mocked(getCurrentUser).mockReset();
  vi.mocked(getTwoFactorStatus).mockReset();
  vi.mocked(updateDAVPasswordPolicy).mockReset();
  vi.mocked(listPasskeys).mockReset();
  vi.mocked(listPasskeys).mockResolvedValue([]);
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'tester@example.com',
    username: 'tester',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    allow_dav_password: false,
  });
  vi.mocked(getTwoFactorStatus).mockResolvedValue({ enabled: false });
});

afterEach(cleanup);

function renderCard() {
  return render(
    <SnackbarProvider>
      <DAVPasswordSettings />
    </SnackbarProvider>,
  );
}

// Issue #4390: the card is only for servers that serve CardDAV or CalDAV.
test.each(['carddav', 'caldav'])('is shown when only %s is on', async (token) => {
  vi.mocked(getHealth).mockResolvedValue(health([token]));
  renderCard();
  expect(await screen.findByRole('switch')).toBeInTheDocument();
});

test('is not shown and reads nothing when CardDAV and CalDAV are both off', async () => {
  vi.mocked(getHealth).mockResolvedValue(health(['contacts']));
  const { container } = renderCard();
  await act(() => Promise.resolve());
  expect(container).toBeEmptyDOMElement();
  expect(getCurrentUser).not.toHaveBeenCalled();
});

test('is hidden until the health answer arrives', () => {
  vi.mocked(getHealth).mockReturnValue(new Promise(() => {}));
  const { container } = renderCard();
  expect(container).toBeEmptyDOMElement();
});

test.each([
  ['the health request fails', () => vi.mocked(getHealth).mockRejectedValue(new Error('boom'))],
  [
    'the answer has no capabilities',
    () => vi.mocked(getHealth).mockResolvedValue(health(undefined)),
  ],
])('is shown when %s', async (_name, arrange) => {
  arrange();
  renderCard();
  expect(await screen.findByRole('switch')).toBeInTheDocument();
});

test('allows the account password on DAV when no second factor is enrolled', async () => {
  vi.mocked(updateDAVPasswordPolicy).mockResolvedValue(true);
  renderCard();

  const toggle = await screen.findByRole('switch');
  fireEvent.click(toggle);

  await waitFor(() => expect(updateDAVPasswordPolicy).toHaveBeenCalledWith(true));
});

test('treats a passkey as an enrolled second factor', async () => {
  vi.mocked(listPasskeys).mockResolvedValue([
    { id: 'pk1', name: 'Laptop', created_at: '2026-01-01T00:00:00Z' },
  ]);
  renderCard();

  const toggle = await screen.findByRole('switch');
  expect(toggle).toBeDisabled();
  expect(screen.getByText(/two-factor authentication is enabled/i)).toBeInTheDocument();
});

test('refreshes when another settings card changes a second factor', async () => {
  vi.mocked(getTwoFactorStatus)
    .mockResolvedValueOnce({ enabled: false })
    .mockResolvedValueOnce({ enabled: true });
  renderCard();

  const toggle = await screen.findByRole('switch');
  expect(toggle).not.toBeDisabled();
  window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));

  await waitFor(() => expect(screen.getByRole('switch')).toBeDisabled());
});

test('disables the setting while a second factor is enrolled', async () => {
  vi.mocked(getTwoFactorStatus).mockResolvedValue({ enabled: true });
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'tester@example.com',
    username: 'tester',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    allow_dav_password: true,
  });
  renderCard();

  const toggle = await screen.findByRole('switch');
  expect(toggle).toBeDisabled();
  expect(screen.getByText(/two-factor authentication is enabled/i)).toBeInTheDocument();
});

const user = {
  id: 1,
  email: 'tester@example.com',
  username: 'tester',
  language: 'en',
  is_admin: false,
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
};
const changeSecondFactor = () =>
  act(() => {
    window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
  });
const saveError = /unable to update the carddav\/caldav password policy/i;
const loadError = /unable to load the carddav\/caldav password policy/i;

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

test('shows the stored value when the save succeeded but the response was lost', async () => {
  vi.mocked(getCurrentUser)
    .mockResolvedValueOnce({ ...user, allow_dav_password: false })
    .mockResolvedValueOnce({ ...user, allow_dav_password: true });
  vi.mocked(updateDAVPasswordPolicy).mockRejectedValue('response lost');
  renderCard();

  fireEvent.click(await screen.findByRole('switch'));

  await waitFor(() => expect(screen.getByRole('switch')).toBeChecked());
  expect(screen.getByRole('switch')).toBeEnabled();
  expect(screen.getByText(saveError)).toBeInTheDocument();
});

test('locks the switch after a 409 for a second factor added elsewhere', async () => {
  vi.mocked(getTwoFactorStatus)
    .mockResolvedValueOnce({ enabled: false })
    .mockResolvedValueOnce({ enabled: true });
  vi.mocked(updateDAVPasswordPolicy).mockRejectedValue('409');
  renderCard();

  fireEvent.click(await screen.findByRole('switch'));

  expect(await screen.findByText(/two-factor authentication is enabled/i)).toBeInTheDocument();
  expect(screen.getByRole('switch')).toBeDisabled();
  expect(screen.getByRole('switch')).not.toBeChecked();
  expect(screen.getByText(saveError)).toBeInTheDocument();
});

test('locks the switch when the first load fails', async () => {
  vi.mocked(getCurrentUser).mockRejectedValue(new Error('offline'));
  renderCard();

  expect(await screen.findByText(loadError)).toBeInTheDocument();
  expect(screen.getByRole('switch')).toBeDisabled();
});

test('locks the switch and keeps the save error when the value cannot be read back', async () => {
  vi.mocked(getCurrentUser)
    .mockResolvedValueOnce({ ...user, allow_dav_password: false })
    .mockRejectedValueOnce(new Error('offline'));
  vi.mocked(updateDAVPasswordPolicy).mockRejectedValue('response lost');
  renderCard();

  fireEvent.click(await screen.findByRole('switch'));

  await waitFor(() => expect(getCurrentUser).toHaveBeenCalledTimes(2));
  expect(await screen.findByText(saveError)).toBeInTheDocument();
  expect(screen.getByRole('switch')).toBeDisabled();
  expect(screen.queryByText(loadError)).not.toBeInTheDocument();
});

test('unlocks the switch once a later read succeeds', async () => {
  vi.mocked(getCurrentUser).mockRejectedValueOnce(new Error('offline'));
  renderCard();
  await screen.findByText(loadError);

  changeSecondFactor();

  await waitFor(() => expect(screen.getByRole('switch')).toBeEnabled());
  expect(screen.queryByText(loadError)).not.toBeInTheDocument();
});

test('reads again after a save when a second factor changed while it was in flight', async () => {
  const save = deferred<boolean>();
  vi.mocked(updateDAVPasswordPolicy).mockReturnValue(save.promise);
  vi.mocked(getTwoFactorStatus)
    .mockResolvedValueOnce({ enabled: false })
    .mockResolvedValue({ enabled: true });
  renderCard();
  fireEvent.click(await screen.findByRole('switch'));

  changeSecondFactor();
  expect(getTwoFactorStatus).toHaveBeenCalledTimes(1);
  await act(async () => save.resolve(true));

  await waitFor(() => expect(screen.getByRole('switch')).toBeDisabled());
  expect(getTwoFactorStatus).toHaveBeenCalledTimes(2);
  expect(screen.getByText(/two-factor authentication is enabled/i)).toBeInTheDocument();
});

test('a read still in flight when the switch is tapped cannot undo the save', async () => {
  const stale = deferred<typeof user & { allow_dav_password: boolean }>();
  vi.mocked(getCurrentUser)
    .mockResolvedValueOnce({ ...user, allow_dav_password: false })
    .mockReturnValueOnce(stale.promise)
    .mockResolvedValue({ ...user, allow_dav_password: true });
  vi.mocked(updateDAVPasswordPolicy).mockResolvedValue(true);
  renderCard();
  const toggle = await screen.findByRole('switch');
  changeSecondFactor();

  fireEvent.click(toggle);
  await waitFor(() => expect(getCurrentUser).toHaveBeenCalledTimes(3));
  await act(async () => stale.resolve({ ...user, allow_dav_password: false }));

  expect(screen.getByRole('switch')).toBeChecked();
});

test('reads once more when a second factor changes during the read after a failed save', async () => {
  const slow = deferred<{ enabled: boolean }>();
  vi.mocked(getTwoFactorStatus)
    .mockResolvedValueOnce({ enabled: false })
    .mockReturnValueOnce(slow.promise)
    .mockResolvedValue({ enabled: true });
  vi.mocked(updateDAVPasswordPolicy).mockRejectedValue('response lost');
  renderCard();
  fireEvent.click(await screen.findByRole('switch'));
  await waitFor(() => expect(getTwoFactorStatus).toHaveBeenCalledTimes(2));

  changeSecondFactor();
  await act(async () => slow.resolve({ enabled: false }));

  expect(await screen.findByText(/two-factor authentication is enabled/i)).toBeInTheDocument();
  expect(screen.getByRole('switch')).toBeDisabled();
  expect(screen.getByText(saveError)).toBeInTheDocument();
});

test('an overtaken read that fails does not lock the switch', async () => {
  let fail!: (reason: Error) => void;
  const stale = new Promise<typeof user & { allow_dav_password: boolean }>((_, reject) => {
    fail = reject;
  });
  vi.mocked(getCurrentUser)
    .mockResolvedValueOnce({ ...user, allow_dav_password: false })
    .mockReturnValueOnce(stale)
    .mockResolvedValue({ ...user, allow_dav_password: true });
  renderCard();
  const toggle = await screen.findByRole('switch');
  changeSecondFactor();
  changeSecondFactor();
  await waitFor(() => expect(toggle).toBeChecked());

  await act(async () => fail(new Error('offline')));

  expect(screen.getByRole('switch')).toBeEnabled();
  expect(screen.queryByText(loadError)).not.toBeInTheDocument();
});
