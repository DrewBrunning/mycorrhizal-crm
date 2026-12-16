import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { HttpResponse } from 'msw';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, test } from 'vitest';
import './i18n/config';
import DeviceAuthPage, { formatUserCode } from './DeviceAuthPage';
import { mockApi, setupMswServer } from './test/mswServer';

setupMswServer();
afterEach(cleanup);

// Issue #3440: the web approval screen for RFC 8628 device authorization.

function renderPage(path = '/device') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <DeviceAuthPage />
    </MemoryRouter>,
  );
}

const pending = {
  name: 'Pixel 8a',
  client_id: 'mycorrhizal-cli',
  scopes: ['api:read', 'api:write'],
  created_at: '2026-12-09T10:00:00Z',
  expires_at: '2026-12-09T10:10:00Z',
};

async function lookUp(code = 'wdjb-mjht') {
  fireEvent.change(screen.getByLabelText(/^Code/), { target: { value: code } });
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));
  await screen.findByText(/Pixel 8a/);
}

test('shows which device is asking before the user decides, and approves with the password', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  const verify = mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
  renderPage();

  await lookUp();
  expect(verify[0].body).toEqual({ user_code: 'wdjb-mjht' });
  expect(screen.getByText(/Only approve a device you are holding/)).toBeTruthy();
  expect(screen.queryByLabelText(/Authenticator code/)).toBeNull();

  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await screen.findByText(/Pixel 8a is signed in/);
  expect(approve[0].body).toEqual({
    user_code: 'wdjb-mjht',
    decision: 'approve',
    current_password: 'pw',
  });
});

test('asks for an authenticator code when two-factor authentication is on', async () => {
  mockApi('get', '/users/2fa/status', { enabled: true });
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
  renderPage();

  await lookUp();
  await screen.findByLabelText(/Authenticator code/);
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.change(screen.getByLabelText(/Authenticator code/), { target: { value: '123456' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await waitFor(() => expect(approve).toHaveLength(1));
  expect(approve[0].body).toMatchObject({ code: '123456' });
});

test('deny sends no credentials and confirms the denial', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', { status: 'denied', name: 'Pixel 8a' });
  renderPage();

  await lookUp();
  fireEvent.change(screen.getByLabelText(/^Current password/), {
    target: { value: 'typed-then-denied' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Deny' }));

  await screen.findByText(/Request denied/);
  expect(approve[0].body).toEqual({ user_code: 'wdjb-mjht', decision: 'deny' });
});

test('shows the translated reason when the code is wrong', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi(
    'post',
    '/device-auth/verify',
    HttpResponse.json(
      {
        error: {
          code: 'INVALID_INPUT',
          message: 'Invalid value',
          reason_code: 'auth_device_auth_user_code_invalid',
        },
      },
      { status: 400 },
    ),
  );
  renderPage();

  fireEvent.change(screen.getByLabelText(/^Code/), { target: { value: 'BBBB-BBBB' } });
  fireEvent.click(screen.getByRole('button', { name: 'Continue' }));

  await screen.findByText('That code is not valid or has expired');
});

test('prefills the code from the user_code query parameter', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  renderPage('/device?user_code=WDJB-MJHT');
  expect((screen.getByLabelText(/^Code/) as HTMLInputElement).value).toBe('WDJB-MJHT');
});

test('shows the code to compare with the device and the access it asks for', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', { ...pending, scopes: ['api:read', 'api:write', 'mcp'] });
  renderPage();

  await lookUp('wdjb mjht');
  // RFC 8628 §5.4: the user confirms the code matches the device, whatever
  // spacing or case they typed (or a verification_uri_complete prefilled).
  expect(screen.getByText('WDJB-MJHT')).toBeTruthy();
  expect(screen.getByText(/it gets this access/)).toBeTruthy();
  const items = screen.getAllByRole('listitem').map((li) => li.textContent);
  expect(items).toHaveLength(2);
});

test('sets the document title to the page heading through the sign-in steps', async () => {
  document.title = 'Mycorrhizal CRM';
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', pending);
  mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
  renderPage();

  expect(document.title).toBe('Sign in a device · Mycorrhizal CRM');
  await lookUp();
  expect(document.title).toBe('Sign in a device · Mycorrhizal CRM');

  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
  await screen.findByText(/Pixel 8a is signed in/);
  expect(document.title).toBe('Sign in a device · Mycorrhizal CRM');
});

test('shows a read-only request as read-only and without MCP write tools (issue #3735)', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', { ...pending, scopes: ['mcp', 'api:read'] });
  renderPage();

  await lookUp();
  const items = screen.getAllByRole('listitem').map((li) => li.textContent);
  expect(items).toEqual(['API (read only)', 'MCP / AI assistant']);
});

test('shows a write request as read and write with MCP write tools available (issue #3735)', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', { ...pending, scopes: ['mcp', 'api:read', 'api:write'] });
  renderPage();

  await lookUp();
  const items = screen.getAllByRole('listitem').map((li) => li.textContent);
  expect(items).toEqual(['API (read and write)', 'MCP / AI assistant (write tools available)']);
});

test('formatUserCode normalises a typed code to the device format', () => {
  expect(formatUserCode('wdjb mjht')).toBe('WDJB-MJHT');
  expect(formatUserCode('WDJB-MJHT')).toBe('WDJB-MJHT');
  expect(formatUserCode('wdj')).toBe('WDJ');
});
