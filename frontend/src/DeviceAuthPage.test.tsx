import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { HttpResponse, http } from 'msw';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test } from 'vitest';
import './i18n/config';
import { API_BASE_URL } from './api/client';
import DeviceAuthPage, { formatUserCode } from './DeviceAuthPage';
import { mockApi, server, setupMswServer } from './test/mswServer';
import {
  cancelledError,
  requestOptionsWire,
  stubWebAuthn,
  unstubWebAuthn,
} from './webauthnTestUtils';

setupMswServer();
beforeEach(() => {
  mockApi('get', '/webauthn/credentials', { credentials: [] });
});
afterEach(() => {
  cleanup();
  unstubWebAuthn();
});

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
  expect(screen.queryByLabelText(/Authenticator or recovery code/)).toBeNull();

  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await screen.findByText(/Pixel 8a is signed in/);
  expect(approve[0].body).toEqual({
    user_code: 'wdjb-mjht',
    decision: 'approve',
    current_password: 'pw',
  });
});

test('a rejected approval shows the error without adding a code field', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', pending);
  mockApi(
    'post',
    '/device-auth/approve',
    HttpResponse.json(
      {
        error: {
          code: 'INVALID_INPUT',
          message: 'Wrong password',
          details: { field: 'current_password', reason: 'Wrong password' },
        },
      },
      { status: 400 },
    ),
  );
  renderPage();

  await lookUp();
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  expect(await screen.findByText('Wrong password')).toBeInTheDocument();
  expect(screen.queryByLabelText(/Authenticator.*code/)).toBeNull();
});

test('asks for an authenticator code when two-factor authentication is on', async () => {
  mockApi('get', '/users/2fa/status', { enabled: true });
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
  renderPage();

  await lookUp();
  await screen.findByLabelText(/Authenticator or recovery code/);
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.change(screen.getByLabelText(/Authenticator or recovery code/), {
    target: { value: '123456' },
  });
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

  expect(document.title).toBe('Sign In a Device · Mycorrhizal CRM');
  await lookUp();
  expect(document.title).toBe('Sign In a Device · Mycorrhizal CRM');

  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
  await screen.findByText(/Pixel 8a is signed in/);
  expect(document.title).toBe('Sign In a Device · Mycorrhizal CRM');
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

// Issue #4069: a passkey-only account still has a second factor, so the
// approval screen must show the second-factor step and accept a passkey
// assertion or a recovery code.
const passkey = { id: 'p1', name: 'Phone', created_at: '2026-01-01T00:00:00Z' };

test('passkey-only account: shows the second-factor step and approves with a passkey', async () => {
  stubWebAuthn();
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('get', '/webauthn/credentials', { credentials: [passkey] });
  mockApi('post', '/webauthn/assert/begin', requestOptionsWire);
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', {
    status: 'approved',
    name: 'Pixel 8a',
  });
  renderPage();

  await lookUp();
  await screen.findByLabelText(/Authenticator or recovery code/);
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Verify with a passkey instead' }));

  await screen.findByText(/Pixel 8a is signed in/);
  expect(approve[0].body).toMatchObject({
    user_code: 'wdjb-mjht',
    decision: 'approve',
    current_password: 'pw',
    assertion: { id: 'cred-id' },
  });
  expect(approve[0].body).not.toHaveProperty('code');
});

test('passkey-only account: a recovery code is accepted', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('get', '/webauthn/credentials', { credentials: [passkey] });
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', {
    status: 'approved',
    name: 'Pixel 8a',
  });
  renderPage();

  await lookUp();
  const codeField = await screen.findByLabelText(/Authenticator or recovery code/);
  expect(codeField).toBeTruthy();
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.change(codeField, { target: { value: 'AAAAA-BBBBB-CCCCC' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await screen.findByText(/Pixel 8a is signed in/);
  expect(approve[0].body).toMatchObject({
    user_code: 'wdjb-mjht',
    decision: 'approve',
    current_password: 'pw',
    code: 'AAAAA-BBBBB-CCCCC',
  });
});

test('a failed status or passkey lookup still lets the user approve with a password', async () => {
  mockApi(
    'get',
    '/users/2fa/status',
    HttpResponse.json({ error: { message: 'down' } }, { status: 500 }),
  );
  mockApi(
    'get',
    '/webauthn/credentials',
    HttpResponse.json({ error: { message: 'down' } }, { status: 500 }),
  );
  mockApi('post', '/device-auth/verify', pending);
  const approve = mockApi('post', '/device-auth/approve', {
    status: 'approved',
    name: 'Pixel 8a',
  });
  renderPage();

  await lookUp();
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await screen.findByText(/Pixel 8a is signed in/);
  expect(approve[0].body).toMatchObject({ current_password: 'pw' });
});

test('shows an error when approving the request fails', async () => {
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('post', '/device-auth/verify', pending);
  mockApi(
    'post',
    '/device-auth/approve',
    HttpResponse.json({ error: { message: 'Approval failed' } }, { status: 400 }),
  );
  renderPage();

  await lookUp();
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  await screen.findByText('Approval failed');
});

test('passkey-only account: a cancelled passkey prompt shows the cancelled message', async () => {
  stubWebAuthn({
    get: () => {
      throw cancelledError();
    },
  });
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('get', '/webauthn/credentials', { credentials: [passkey] });
  mockApi('post', '/webauthn/assert/begin', requestOptionsWire);
  mockApi('post', '/device-auth/verify', pending);
  renderPage();

  await lookUp();
  await screen.findByLabelText(/Authenticator or recovery code/);
  fireEvent.click(await screen.findByRole('button', { name: 'Verify with a passkey instead' }));

  await screen.findByText('The passkey prompt was cancelled or timed out.');
});

test('passkey-only account: a failed passkey start shows the error', async () => {
  stubWebAuthn();
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('get', '/webauthn/credentials', { credentials: [passkey] });
  mockApi(
    'post',
    '/webauthn/assert/begin',
    HttpResponse.json({ error: { message: 'Passkey check failed' } }, { status: 400 }),
  );
  mockApi('post', '/device-auth/verify', pending);
  renderPage();

  await lookUp();
  await screen.findByLabelText(/Authenticator or recovery code/);
  fireEvent.click(await screen.findByRole('button', { name: 'Verify with a passkey instead' }));

  await screen.findByText('Passkey check failed');
});

// Issue #4121: a failed status read must not hide the code field forever, and
// a missing-code rejection must leave the user something actionable.
test('after a failed status read, a missing-code rejection shows, requires and focuses the code field', async () => {
  mockApi(
    'get',
    '/users/2fa/status',
    HttpResponse.json(
      { error: { code: 'INTERNAL_ERROR', message: 'status down' } },
      { status: 500 },
    ),
  );
  mockApi('post', '/device-auth/verify', pending);
  const bodies: Array<Record<string, unknown>> = [];
  server.use(
    http.post(`${API_BASE_URL}/device-auth/approve`, async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      bodies.push(body);
      if (bodies.length === 1) {
        return HttpResponse.json(
          {
            error: {
              code: 'MISSING_FIELD',
              message: "Required field 'code' is missing",
              details: { field: 'code' },
              reason_code: 'validation_missing_field',
              reason_params: { field: 'code' },
            },
          },
          { status: 400 },
        );
      }
      return HttpResponse.json({ status: 'approved', name: 'Pixel 8a' });
    }),
  );
  renderPage();

  await lookUp();
  const optional = await screen.findByLabelText('Authenticator or recovery code (optional)');
  expect(optional).not.toBeRequired();
  fireEvent.change(screen.getByLabelText(/^Current password/), { target: { value: 'pw' } });
  fireEvent.change(optional, { target: { value: '123456' } });
  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));

  expect(await screen.findByText("Required field 'code' is missing")).toBeInTheDocument();
  const required = await screen.findByLabelText('Authenticator or recovery code *');
  expect(required).toBeRequired();
  expect(required).toHaveValue('123456');
  await waitFor(() => expect(required).toHaveFocus());
  expect(bodies[0]).toMatchObject({ code: '123456' });

  fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
  expect(await screen.findByText(/Pixel 8a is signed in/)).toBeInTheDocument();
  expect(bodies[1]).toMatchObject({ code: '123456' });
});
