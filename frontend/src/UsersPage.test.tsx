import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import './i18n/config';
import {
  createUser,
  deleteUser,
  getAdminDeviceGrants,
  getUsers,
  resetUserTwoFactor,
  triggerReminders,
  updateUser,
} from './api/admin';
import { fetchAndCacheUserInfo, isAdmin } from './auth';
import { SnackbarProvider } from './context/SnackbarContext';
import type { User } from './types';
import UsersPage from './UsersPage';
import { UserFacingError } from './utils/userFacingError';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('./api/admin', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/admin')>();
  return {
    ...actual,
    getUsers: vi.fn(),
    createUser: vi.fn(),
    updateUser: vi.fn(),
    deleteUser: vi.fn(),
    resetUserTwoFactor: vi.fn(),
    getAdminDeviceGrants: vi.fn(),
    adminRevokeDeviceGrant: vi.fn(),
    adminRevokeAllDeviceGrants: vi.fn(),
    triggerReminders: vi.fn(),
  };
});
vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, isAdmin: vi.fn(), fetchAndCacheUserInfo: vi.fn() };
});

// MUI's useMediaQuery needs window.matchMedia; jsdom provides none, so tests
// must install it. Default to `false` (desktop/table layout); the T32 stacked
// test flips it to simulate a phone-width viewport.
function mockMatchMedia(matches: boolean) {
  window.matchMedia = vi.fn().mockImplementation(() => ({
    matches,
    media: '',
    onchange: null,
    addListener: vi.fn(),
    removeListener: vi.fn(),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    dispatchEvent: vi.fn(),
  }));
}

function user(overrides: Partial<User> = {}): User {
  return {
    id: 1,
    username: 'alice',
    email: 'alice@example.com',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

beforeEach(() => {
  mockMatchMedia(false);
  vi.mocked(getUsers).mockReset();
  vi.mocked(createUser).mockReset();
  vi.mocked(updateUser).mockReset();
  vi.mocked(deleteUser).mockReset();
  vi.mocked(resetUserTwoFactor).mockReset();
  vi.mocked(getAdminDeviceGrants).mockReset();
  vi.mocked(triggerReminders).mockReset();
  vi.mocked(isAdmin).mockReset();
  vi.mocked(isAdmin).mockReturnValue(true);
  vi.mocked(fetchAndCacheUserInfo).mockReset();
  localStorage.clear();
});

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/users']}>
      <SnackbarProvider>
        <Routes>
          <Route path="/users" element={<UsersPage />} />
          <Route path="/" element={<div>DASHBOARD PAGE</div>} />
        </Routes>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

test('a non-admin visiting the page is redirected away', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  vi.mocked(getUsers).mockResolvedValue({
    users: [],
    total: 0,
    page: 1,
    limit: 25,
    total_pages: 0,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('DASHBOARD PAGE')).toBeInTheDocument());
});

test('lists users with their role', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [
      user({ username: 'root-admin', is_admin: true }),
      user({ id: 2, username: 'plain-user' }),
    ],
    total: 2,
    page: 1,
    limit: 25,
    total_pages: 1,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('root-admin')).toBeInTheDocument());
  expect(screen.getByText('plain-user')).toBeInTheDocument();
  expect(screen.getByText('Admin')).toBeInTheDocument();
  expect(screen.getByText('User')).toBeInTheDocument();
});

test('the enrolled-devices action opens the biometric device dialog', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ username: 'alice' })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(getAdminDeviceGrants).mockResolvedValue({
    device_grants: [
      {
        id: 4,
        label: 'Pixel 8a',
        created_at: '2026-11-01T10:00:00Z',
        last_used_at: null,
        revoked_at: null,
      },
    ],
  });

  renderPage();
  await waitFor(() => expect(screen.getByText('alice')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Manage enrolled devices for alice' }));

  expect(
    await screen.findByRole('heading', { name: 'Enrolled devices for alice' }),
  ).toBeInTheDocument();
  expect(getAdminDeviceGrants).toHaveBeenCalledWith(1);
});

test('reflows to stacked user cards below the sm breakpoint (T32)', async () => {
  mockMatchMedia(true);
  vi.mocked(getUsers).mockResolvedValue({
    users: [
      user({ username: 'card-admin', email: 'admin@example.com', is_admin: true }),
      user({ id: 3, username: 'card-user', email: 'a-very-long-address@example.com' }),
    ],
    total: 2,
    page: 1,
    limit: 25,
    total_pages: 1,
  });

  renderPage();

  await waitFor(() => expect(screen.getByText('card-admin')).toBeInTheDocument());
  // No table at phone width — each user is a card, and the edit, reset-2FA,
  // and delete actions all remain reachable.
  expect(screen.queryByRole('table')).toBeNull();
  expect(screen.getByText('admin@example.com')).toBeInTheDocument();
  expect(screen.getAllByTitle('Edit')).toHaveLength(2);
  expect(screen.getAllByTitle('Reset 2FA')).toHaveLength(2);
  expect(screen.getAllByTitle('Delete')).toHaveLength(2);
});

test('shows the empty state when there are no users', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [],
    total: 0,
    page: 1,
    limit: 25,
    total_pages: 0,
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());
});

test('a load failure surfaces the error', async () => {
  vi.mocked(getUsers).mockRejectedValue(new UserFacingError('network down'));
  renderPage();

  await waitFor(() => expect(screen.getByText('network down')).toBeInTheDocument());
});

test('creating a user submits the form, refetches the current page, and shows the new user', async () => {
  // Initial load is empty; after create, the page is refetched (not spliced
  // locally — the list is server-paginated) and now includes the new user.
  vi.mocked(getUsers)
    .mockResolvedValueOnce({ users: [], total: 0, page: 1, limit: 25, total_pages: 0 })
    .mockResolvedValueOnce({
      users: [user({ id: 11, username: 'brand-new', email: 'brand-new@example.com' })],
      total: 1,
      page: 1,
      limit: 25,
      total_pages: 1,
    });
  vi.mocked(createUser).mockResolvedValue(
    user({ id: 11, username: 'brand-new', email: 'brand-new@example.com' }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add user/i }));

  fireEvent.change(screen.getByLabelText('Username *'), { target: { value: 'brand-new' } });
  fireEvent.change(screen.getByLabelText('Email *'), {
    target: { value: 'brand-new@example.com' },
  });
  fireEvent.change(screen.getByLabelText('Password *'), { target: { value: 'brandNewPassw0rd!' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createUser).toHaveBeenCalledWith({
      username: 'brand-new',
      email: 'brand-new@example.com',
      password: 'brandNewPassw0rd!',
      is_admin: false,
    }),
  );
  await waitFor(() => expect(screen.getByText('brand-new')).toBeInTheDocument());
  // The refetch, not a local splice, is what supplied the row above.
  expect(getUsers).toHaveBeenCalledTimes(2);
});

test('creating an admin user includes is_admin in the create payload', async () => {
  vi.mocked(getUsers)
    .mockResolvedValueOnce({ users: [], total: 0, page: 1, limit: 25, total_pages: 0 })
    .mockResolvedValueOnce({
      users: [
        user({ id: 12, username: 'new-admin', email: 'new-admin@example.com', is_admin: true }),
      ],
      total: 1,
      page: 1,
      limit: 25,
      total_pages: 1,
    });
  vi.mocked(createUser).mockResolvedValue(
    user({ id: 12, username: 'new-admin', email: 'new-admin@example.com', is_admin: true }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add user/i }));

  fireEvent.change(screen.getByLabelText('Username *'), { target: { value: 'new-admin' } });
  fireEvent.change(screen.getByLabelText('Email *'), {
    target: { value: 'new-admin@example.com' },
  });
  fireEvent.change(screen.getByLabelText('Password *'), { target: { value: 'brandNewPassw0rd!' } });
  fireEvent.click(screen.getByLabelText('Administrator'));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createUser).toHaveBeenCalledWith({
      username: 'new-admin',
      email: 'new-admin@example.com',
      password: 'brandNewPassw0rd!',
      is_admin: true,
    }),
  );
});

test('a failed create surfaces the error and keeps the dialog open', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [],
    total: 0,
    page: 1,
    limit: 25,
    total_pages: 0,
  });
  vi.mocked(createUser).mockRejectedValue(new UserFacingError('Username or email already in use'));

  renderPage();
  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add user/i }));

  fireEvent.change(screen.getByLabelText('Username *'), { target: { value: 'taken' } });
  fireEvent.change(screen.getByLabelText('Email *'), { target: { value: 'taken@example.com' } });
  fireEvent.change(screen.getByLabelText('Password *'), { target: { value: 'brandNewPassw0rd!' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(screen.getByText('Username or email already in use')).toBeInTheDocument(),
  );
  // Dialog stays open with the entered values, ready to retry.
  expect(screen.getByLabelText('Username *')).toBeInTheDocument();
});

test('closing and reopening the create dialog resets the form', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [],
    total: 0,
    page: 1,
    limit: 25,
    total_pages: 0,
  });

  renderPage();
  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add user/i }));
  fireEvent.change(screen.getByLabelText('Username *'), { target: { value: 'abandoned' } });
  fireEvent.click(screen.getByRole('button', { name: /^cancel$/i }));

  // The dialog's exit transition is async even under fireEvent, so wait for
  // it to fully unmount (and stop shadowing the underlying page from the
  // accessibility tree) before reopening it.
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add user/i }));
  expect((screen.getByLabelText('Username *') as HTMLInputElement).value).toBe('');
});

test('editing a user prefills the form and only submits changed fields', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 7, username: 'original', email: 'original@example.com' })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(updateUser).mockResolvedValue(
    user({ id: 7, username: 'renamed', email: 'original@example.com' }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByText('original')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Edit'));
  const usernameInput = screen.getByLabelText('Username') as HTMLInputElement;
  expect(usernameInput.value).toBe('original');

  fireEvent.change(usernameInput, { target: { value: 'renamed' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(updateUser).toHaveBeenCalledWith(7, { username: 'renamed' }));
});

test('promoting a user to admin includes is_admin in the update', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 9, username: 'future-admin', is_admin: false })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(updateUser).mockResolvedValue(
    user({ id: 9, username: 'future-admin', is_admin: true }),
  );

  renderPage();
  await waitFor(() => expect(screen.getByText('future-admin')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Edit'));
  fireEvent.click(screen.getByLabelText('Administrator'));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(updateUser).toHaveBeenCalledWith(9, { is_admin: true }));
});

test('deleting a user requires confirmation and warns it is permanent', async () => {
  vi.mocked(getUsers)
    .mockResolvedValueOnce({
      users: [user({ id: 4, username: 'to-delete' })],
      total: 1,
      page: 1,
      limit: 25,
      total_pages: 1,
    })
    .mockResolvedValueOnce({
      users: [],
      total: 0,
      page: 1,
      limit: 25,
      total_pages: 0,
    });
  vi.mocked(deleteUser).mockResolvedValue(undefined);

  renderPage();
  await waitFor(() => expect(screen.getByText('to-delete')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Delete'));
  expect(deleteUser).not.toHaveBeenCalled();
  expect(screen.getByText(/permanently delete the user/i)).toBeInTheDocument();

  fireEvent.click(screen.getAllByRole('button', { name: /^delete$/i })[0]);

  await waitFor(() => expect(deleteUser).toHaveBeenCalledWith(4));
  await waitFor(() => expect(screen.queryByText('to-delete')).not.toBeInTheDocument());
  expect(getUsers).toHaveBeenCalledTimes(2);
});

test('a failed delete surfaces the error and keeps the user listed', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 5, username: 'stubborn' })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(deleteUser).mockRejectedValue(new UserFacingError('cannot delete the last admin'));

  renderPage();
  await waitFor(() => expect(screen.getByText('stubborn')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Delete'));
  fireEvent.click(screen.getAllByRole('button', { name: /^delete$/i })[0]);

  await waitFor(() => expect(screen.getByText('cannot delete the last admin')).toBeInTheDocument());
  expect(screen.getByText('stubborn')).toBeInTheDocument();
});

test('resetting 2FA requires confirmation, warns what it does, and shows success (issue #592)', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 6, username: 'locked-out' })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(resetUserTwoFactor).mockResolvedValue(user({ id: 6, username: 'locked-out' }));

  renderPage();
  await waitFor(() => expect(screen.getByText('locked-out')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Reset 2FA'));
  expect(resetUserTwoFactor).not.toHaveBeenCalled();
  expect(
    screen.getByText(
      /disables their authenticator app, removes any registered passkeys, deletes their recovery codes/i,
    ),
  ).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /^reset 2fa$/i }));

  await waitFor(() => expect(resetUserTwoFactor).toHaveBeenCalledWith(6));
  await waitFor(() =>
    expect(
      screen.getByText('Two-factor authentication reset for "locked-out"'),
    ).toBeInTheDocument(),
  );
  // Unlike delete, the row itself is untouched -- the user still exists.
  expect(screen.getByText('locked-out')).toBeInTheDocument();
});

test('a failed 2FA reset surfaces the error in the dialog and keeps it open', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 8, username: 'stubborn-lockout' })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(resetUserTwoFactor).mockRejectedValue(new UserFacingError('User not found'));

  renderPage();
  await waitFor(() => expect(screen.getByText('stubborn-lockout')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Reset 2FA'));
  fireEvent.click(screen.getByRole('button', { name: /^reset 2fa$/i }));

  await waitFor(() => expect(screen.getByText('User not found')).toBeInTheDocument());
  // The confirmation dialog itself stays open, ready to retry or cancel.
  expect(screen.getByRole('button', { name: /^reset 2fa$/i })).toBeInTheDocument();
});

test('triggering reminder emails calls the endpoint', async () => {
  vi.mocked(getUsers).mockResolvedValue({
    users: [],
    total: 0,
    page: 1,
    limit: 25,
    total_pages: 0,
  });
  vi.mocked(triggerReminders).mockResolvedValue(undefined);

  renderPage();
  await waitFor(() => expect(screen.getByText('No users found')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /send reminder emails/i }));

  await waitFor(() => expect(triggerReminders).toHaveBeenCalled());
});

test('editing the signed-in user refreshes cached user info (#4129)', async () => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'alice', is_admin: true }),
  );
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 1, username: 'alice', is_admin: true })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(updateUser).mockResolvedValue(user({ id: 1, username: 'alice', is_admin: false }));
  vi.mocked(fetchAndCacheUserInfo).mockImplementation(async () => {
    const updated = { user_id: 1, username: 'alice', is_admin: false };
    localStorage.setItem('user_info', JSON.stringify(updated));
    return { ...updated, self_contact_vcard_uid: null };
  });

  renderPage();
  await waitFor(() => expect(screen.getByText('alice')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Edit'));
  fireEvent.click(screen.getByLabelText('Administrator'));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(updateUser).toHaveBeenCalledWith(1, { is_admin: false }));
  await waitFor(() => expect(fetchAndCacheUserInfo).toHaveBeenCalledTimes(1));
  expect(JSON.parse(localStorage.getItem('user_info') || '{}').is_admin).toBe(false);
});

test('editing another user does not refetch /users/me (#4129)', async () => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'alice', is_admin: true }),
  );
  vi.mocked(getUsers).mockResolvedValue({
    users: [user({ id: 7, username: 'other', is_admin: false })],
    total: 1,
    page: 1,
    limit: 25,
    total_pages: 1,
  });
  vi.mocked(updateUser).mockResolvedValue(user({ id: 7, username: 'renamed' }));

  renderPage();
  await waitFor(() => expect(screen.getByText('other')).toBeInTheDocument());

  fireEvent.click(screen.getByTitle('Edit'));
  fireEvent.change(screen.getByLabelText('Username'), { target: { value: 'renamed' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() => expect(updateUser).toHaveBeenCalledWith(7, { username: 'renamed' }));
  expect(fetchAndCacheUserInfo).not.toHaveBeenCalled();
});

test('deleting the last row on a later page moves to the previous page and refetches (#4128)', async () => {
  const pageOne = Array.from({ length: 25 }, (_, i) =>
    user({ id: i + 1, username: `user-${i + 1}` }),
  );
  vi.mocked(getUsers).mockImplementation(async (page = 1) => {
    if (page === 1) {
      return { users: pageOne, total: 26, page: 1, limit: 25, total_pages: 2 };
    }
    return {
      users: [user({ id: 26, username: 'last-user' })],
      total: 26,
      page: 2,
      limit: 25,
      total_pages: 2,
    };
  });
  vi.mocked(deleteUser).mockResolvedValue(undefined);

  renderPage();
  await waitFor(() => expect(screen.getByText('user-1')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Go to next page' }));
  await waitFor(() => expect(screen.getByText('last-user')).toBeInTheDocument());

  const row = screen.getByText('last-user').closest('tr') as HTMLElement;
  fireEvent.click(within(row).getByTitle('Delete'));
  fireEvent.click(screen.getAllByRole('button', { name: /^delete$/i })[0]);

  await waitFor(() => expect(deleteUser).toHaveBeenCalledWith(26));
  await waitFor(() => expect(getUsers).toHaveBeenLastCalledWith(1, 25));
  await waitFor(() => expect(screen.getByText('user-1')).toBeInTheDocument());
  expect(screen.queryByText('last-user')).not.toBeInTheDocument();
});
