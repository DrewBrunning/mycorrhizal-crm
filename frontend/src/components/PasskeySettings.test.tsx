import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { focusAndClick, installClipboard, restoreClipboard } from '../testSupport/clipboard';
import {
  cancelledError,
  creationOptionsWire,
  fakeAttestation,
  requestOptionsWire,
  stubWebAuthn,
  unstubWebAuthn,
} from '../webauthnTestUtils';
import PasskeySettings from './PasskeySettings';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  restoreClipboard();
  localStorage.clear();
  unstubWebAuthn();
});

type Handler = (init?: RequestInit) => unknown;

// Routes by "METHOD /path-fragment"; each handler may return `{ ok: false, body }`.
function mockFetch(handlers: Record<string, Handler>) {
  const entries = Object.entries(handlers);
  if (!entries.some(([pattern]) => pattern.endsWith('/users/2fa/status'))) {
    entries.push(['GET /users/2fa/status', () => ({ enabled: false })]);
  }
  if (!entries.some(([pattern]) => pattern.includes('/webauthn/credentials'))) {
    entries.push(['GET /webauthn/credentials', () => ({ credentials: [] })]);
  }
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${url}`;
    for (const [pattern, respond] of entries) {
      const [method, fragment] = pattern.split(' ');
      if (key.startsWith(method) && url.includes(fragment)) {
        const result = respond(init);
        const wrapped =
          result && typeof result === 'object' && 'body' in result
            ? (result as { body: unknown; ok?: boolean })
            : { body: result, ok: true };
        const ok = wrapped.ok !== false;
        const text = JSON.stringify(wrapped.body);
        return {
          ok,
          status: ok ? 200 : 400,
          json: async () => wrapped.body,
          text: async () => text,
        };
      }
    }
    throw new Error(`unexpected fetch: ${key}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const laptop = {
  id: 'p1',
  name: 'Laptop',
  created_at: '2026-01-05T12:00:00Z',
  last_used_at: '2026-02-01T12:00:00Z',
};
const yubikey = {
  id: 'p2',
  name: 'YubiKey',
  created_at: '2026-01-06T12:00:00Z',
  last_used_at: null,
};

// Adding a passkey from Settings re-authenticates first (maintainer spec):
// Add opens the dialog, which needs the account password even for a first
// passkey.
async function addWithPassword(password = 'hunter22') {
  fireEvent.click(screen.getByRole('button', { name: 'Add a passkey' }));
  const dialog = await screen.findByRole('dialog');
  const confirm = within(dialog).getByRole('button', { name: 'Verify and continue' });
  expect(confirm).toBeDisabled();
  fireEvent.change(within(dialog).getByLabelText('Current password *'), {
    target: { value: password },
  });
  // A first passkey needs no second-factor code.
  expect(
    within(dialog).queryByLabelText('Verification or recovery code *'),
  ).not.toBeInTheDocument();
  fireEvent.click(confirm);
  return dialog;
}

function renderCard() {
  return render(
    <SnackbarProvider>
      <PasskeySettings />
    </SnackbarProvider>,
  );
}

test('lists enrolled passkeys with created / last-used info', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop, yubikey] }) });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  expect(screen.getByText('YubiKey')).toBeInTheDocument();
  expect(screen.getByText(/last used/)).toBeInTheDocument();
  expect(screen.getByText(/never used/)).toBeInTheDocument();
});

test('shows an empty state when there are none', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [] }) });
  renderCard();
  expect(await screen.findByText('No passkeys yet.')).toBeInTheDocument();
});

test('a failed list load shows the error with Retry, never the empty state (issue #1779)', async () => {
  stubWebAuthn();
  let fail = true;
  mockFetch({
    'GET /webauthn/credentials': () =>
      fail ? { ok: false, body: { error: { message: 'boom' } } } : { credentials: [laptop] },
  });
  renderCard();
  expect(await screen.findByText('boom')).toBeInTheDocument();
  expect(screen.queryByText('No passkeys yet.')).not.toBeInTheDocument();

  // Retry refetches in place.
  fail = false;
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  expect(screen.queryByText('boom')).not.toBeInTheDocument();
});

test('explains and disables enrollment when the browser has no WebAuthn', async () => {
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [] }) });
  renderCard();
  expect(await screen.findByText("This browser doesn't support passkeys.")).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add a passkey' })).not.toBeInTheDocument();
});

test('enrollment: register-begin → create() → register-finish → list refresh', async () => {
  const { create } = stubWebAuthn();
  let listed = [] as (typeof laptop)[];
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: listed }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => {
      listed = [laptop];
      return { id: 'p1', name: 'Laptop', created_at: laptop.created_at, recovery_codes: [] };
    },
  });
  renderCard();
  await screen.findByText('No passkeys yet.');

  fireEvent.change(screen.getByLabelText('Passkey name (optional)'), {
    target: { value: 'Laptop' },
  });
  await addWithPassword();

  expect(await screen.findByText('Passkey added.')).toBeInTheDocument();
  expect(create).toHaveBeenCalledTimes(1);
  const begin = fetchMock.mock.calls.find(([u]) => String(u).includes('register/begin'));
  expect(JSON.parse(String(begin?.[1]?.body))).toEqual({
    name: 'Laptop',
    current_password: 'hunter22',
  });
  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  // No recovery codes minted → no recovery dialog.
  expect(screen.queryByText('Recovery codes')).not.toBeInTheDocument();
});

test('first second factor: the minted recovery codes are shown once', async () => {
  stubWebAuthn();
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => ({
      id: 'p1',
      name: 'Laptop',
      created_at: 'x',
      recovery_codes: ['AAAA-1111', 'BBBB-2222'],
    }),
  });
  const copied = installClipboard('working');
  renderCard();
  await screen.findByText('No passkeys yet.');

  await addWithPassword();

  expect(await screen.findByText('AAAA-1111')).toBeInTheDocument();
  expect(screen.getByText('BBBB-2222')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Copy all codes' }));
  await waitFor(() => expect(copied).toEqual(['AAAA-1111\nBBBB-2222']));
  fireEvent.click(screen.getByRole('button', { name: 'Done' }));
  await waitFor(() => expect(screen.queryByText('AAAA-1111')).not.toBeInTheDocument());
});

test('a cancelled ceremony shows the cancelled message and never calls finish', async () => {
  stubWebAuthn({
    create: () => {
      throw cancelledError();
    },
  });
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
  });
  renderCard();
  await screen.findByText('No passkeys yet.');

  await addWithPassword();

  expect(
    await screen.findByText('The passkey prompt was cancelled or timed out.'),
  ).toBeInTheDocument();
  expect(fetchMock.mock.calls.some(([u]) => String(u).includes('register/finish'))).toBe(false);
  // Cancel returns to the card with Add usable again.
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.getByRole('button', { name: 'Add a passkey' })).toBeEnabled();
});

test('a backend failure shows the backend message', async () => {
  stubWebAuthn();
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => ({
      ok: false,
      body: { error: { message: 'OIDC accounts cannot enroll passkeys' } },
    }),
  });
  renderCard();
  await screen.findByText('No passkeys yet.');

  await addWithPassword();

  expect(await screen.findByText(/OIDC accounts cannot enroll passkeys/)).toBeInTheDocument();
});

test('a non-Error rejection falls back to the generic add error', async () => {
  stubWebAuthn({
    create: () => {
      throw 'nope';
    },
  });
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
  });
  renderCard();
  await screen.findByText('No passkeys yet.');
  await addWithPassword();
  expect(await screen.findByText(/couldn't add the passkey/)).toBeInTheDocument();
});

test('removal requires the proof dialog; the code is sent and the list refreshes', async () => {
  stubWebAuthn();
  let listed = [laptop, yubikey];
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: listed }),
    'DELETE /webauthn/credentials/p1': () => {
      listed = [yubikey];
      return { message: 'Passkey removed' };
    },
  });
  renderCard();
  await screen.findByText('Laptop');

  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  // Nothing is deleted until a proof is submitted.
  expect(fetchMock.mock.calls.some(([, i]) => i?.method === 'DELETE')).toBe(false);
  const confirm = within(dialog).getByRole('button', { name: 'Remove passkey' });
  expect(confirm).toBeDisabled();

  fireEvent.change(within(dialog).getByLabelText('Verification code *'), {
    target: { value: '123456' },
  });
  fireEvent.click(confirm);

  expect(await screen.findByText('Passkey removed.')).toBeInTheDocument();
  const del = fetchMock.mock.calls.find(([, i]) => i?.method === 'DELETE');
  expect(JSON.parse(String(del?.[1]?.body))).toEqual({ code: '123456' });
  await waitFor(() => expect(screen.queryByText('Laptop')).not.toBeInTheDocument());
});

test('a rejected proof code keeps the dialog open with the backend message', async () => {
  stubWebAuthn();
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop] }),
    'DELETE /webauthn/credentials/p1': () => ({
      ok: false,
      body: { error: { message: 'Invalid code. Please try again.' } },
    }),
  });
  renderCard();
  await screen.findByText('Laptop');

  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('Verification code *'), {
    target: { value: '000000' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Remove passkey' }));

  expect(await within(dialog).findByText(/Invalid code/)).toBeInTheDocument();
  expect(screen.getByText('Laptop')).toBeInTheDocument();
});

test('removal can be proven with another passkey (assertion), only offered when one remains', async () => {
  const { get } = stubWebAuthn();
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop, yubikey] }),
    'POST /webauthn/assert/begin': () => requestOptionsWire,
    'DELETE /webauthn/credentials/p1': () => ({ message: 'Passkey removed' }),
  });
  renderCard();
  await screen.findByText('Laptop');

  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(
    within(dialog).getByRole('button', { name: 'Verify with another passkey instead' }),
  );

  expect(await screen.findByText('Passkey removed.')).toBeInTheDocument();
  expect(get).toHaveBeenCalledTimes(1);
  const begin = fetchMock.mock.calls.find(([u]) => String(u).includes('/webauthn/assert/begin'));
  expect(JSON.parse(String(begin?.[1]?.body))).toEqual({ exclude_id: 'p1' });
  const del = fetchMock.mock.calls.find(([, i]) => i?.method === 'DELETE');
  expect(JSON.parse(String(del?.[1]?.body))).toMatchObject({ assertion: { id: 'cred-id' } });
});

test('a failed proof begin shows the backend message and deletes nothing', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop, yubikey] }),
    'POST /webauthn/assert/begin': () => ({
      ok: false,
      body: { message: 'No other passkey is registered to verify with' },
    }),
  });
  renderCard();
  await screen.findByText('Laptop');
  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(
    within(dialog).getByRole('button', { name: 'Verify with another passkey instead' }),
  );

  expect(await within(dialog).findByText(/No other passkey is registered/)).toBeInTheDocument();
  expect(fetchMock.mock.calls.some(([, i]) => i?.method === 'DELETE')).toBe(false);
});

test('the another-passkey route is hidden when this is the only passkey', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop] }) });
  renderCard();
  await screen.findByText('Laptop');
  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  expect(
    within(dialog).queryByRole('button', { name: 'Verify with another passkey instead' }),
  ).not.toBeInTheDocument();
});

test('a cancelled proof ceremony shows the cancelled message and deletes nothing', async () => {
  stubWebAuthn({
    get: () => {
      throw cancelledError();
    },
  });
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop, yubikey] }),
    'POST /webauthn/assert/begin': () => requestOptionsWire,
  });
  renderCard();
  await screen.findByText('Laptop');
  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(
    within(dialog).getByRole('button', { name: 'Verify with another passkey instead' }),
  );

  expect(await within(dialog).findByText(/cancelled or timed out/)).toBeInTheDocument();
  expect(fetchMock.mock.calls.some(([, i]) => i?.method === 'DELETE')).toBe(false);
  expect(within(dialog).getByRole('button', { name: 'Remove passkey' })).toBeDisabled();
});

test('Cancel closes the proof dialog without deleting', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop] }) });
  renderCard();
  await screen.findByText('Laptop');
  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(fetchMock.mock.calls.some(([, i]) => i?.method === 'DELETE')).toBe(false);
});

// Issue #1793: a passkey label is editable after enrollment, and renaming is
// proof-free (unlike adding/removing a factor).
test('renames an existing passkey without a second-factor proof', async () => {
  stubWebAuthn();
  let listed = [laptop];
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: listed }),
    'PATCH /webauthn/credentials/p1': (init) => {
      const body = JSON.parse(String(init?.body));
      listed = [{ ...laptop, name: body.name }];
      return listed[0];
    },
  });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Rename passkey Laptop' }));

  const dialog = await screen.findByRole('dialog');
  const nameInput = within(dialog).getByLabelText(/passkey name/i);
  expect(nameInput).toHaveValue('Laptop');
  fireEvent.change(nameInput, { target: { value: 'Kitchen tablet' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Passkey renamed.')).toBeInTheDocument();
  expect(await screen.findByText('Kitchen tablet')).toBeInTheDocument();
  const patch = fetchMock.mock.calls.find(
    ([url, init]) => String(url).includes('/webauthn/credentials/p1') && init?.method === 'PATCH',
  );
  expect(patch).toBeDefined();
  expect(JSON.parse(String(patch?.[1]?.body))).toEqual({ name: 'Kitchen tablet' });
  // No TOTP/recovery-code proof dialog appeared.
  expect(screen.queryByText('Verify it\u2019s you')).not.toBeInTheDocument();
});

test('cancelling a rename closes the dialog without sending a request', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop] }) });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Rename passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(fetchMock.mock.calls.some(([, init]) => init?.method === 'PATCH')).toBe(false);
});

test('an empty rename is disabled, and a backend failure keeps the dialog open with its message', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop] }),
    'PATCH /webauthn/credentials/p1': () => ({
      ok: false,
      body: { error: { message: 'Rename rejected' } },
    }),
  });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Rename passkey Laptop' }));
  const dialog = await screen.findByRole('dialog');
  const nameInput = within(dialog).getByLabelText(/passkey name/i);

  fireEvent.change(nameInput, { target: { value: '   ' } });
  expect(within(dialog).getByRole('button', { name: 'Save' })).toBeDisabled();

  fireEvent.change(nameInput, { target: { value: 'Kitchen tablet' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

  expect(await within(dialog).findByText('Rename rejected')).toBeInTheDocument();
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect(nameInput).toHaveValue('Kitchen tablet');
  expect(fetchMock.mock.calls.filter(([, init]) => init?.method === 'PATCH')).toHaveLength(1);
});

test('Escape closes the rename dialog without renaming', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop] }) });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Rename passkey Laptop' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();

  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape', code: 'Escape' });

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('Escape closes the removal dialog without removing', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [laptop] }) });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Remove passkey Laptop' }));
  expect(await screen.findByRole('dialog')).toBeInTheDocument();

  fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape', code: 'Escape' });

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.getByText('Laptop')).toBeInTheDocument();
});

// Issue #2920: `err instanceof Error && err.message ? err.message : …` showed
// the raw browser text; getErrorMessage() names a network failure instead.
test('a network failure during enrollment shows the localized network message', async () => {
  stubWebAuthn({
    create: () => {
      throw new TypeError('Failed to fetch');
    },
  });
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
  });
  renderCard();
  await screen.findByText('No passkeys yet.');
  await addWithPassword();
  expect(
    await screen.findByText("Couldn't reach the server. Check your connection and try again."),
  ).toBeInTheDocument();
  expect(screen.queryByText(/Failed to fetch/)).not.toBeInTheDocument();
});

test('reloads the second-factor status on mycorrhizal:second-factor-changed and requires a code', async () => {
  stubWebAuthn();
  let enabled = false;
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'GET /users/2fa/status': () => ({ enabled }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => ({
      id: 'p1',
      name: 'Laptop',
      created_at: 'x',
      recovery_codes: [],
    }),
  });
  const statusCalls = () =>
    fetchMock.mock.calls.filter(([url]) => String(url).includes('/users/2fa/status')).length;
  renderCard();
  await screen.findByText('No passkeys yet.');
  await waitFor(() => expect(statusCalls()).toBe(1));

  enabled = true;
  act(() => {
    window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
  });
  await waitFor(() => expect(statusCalls()).toBe(2));

  fireEvent.click(screen.getByRole('button', { name: 'Add a passkey' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('Current password *'), {
    target: { value: 'hunter22' },
  });
  const code = within(dialog).getByLabelText('Verification or recovery code *');
  fireEvent.change(code, { target: { value: '123456' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Verify and continue' }));

  expect(await screen.findByText('Passkey added.')).toBeInTheDocument();
  const begin = fetchMock.mock.calls.find(([url]) => String(url).includes('register/begin'));
  expect(JSON.parse(String(begin?.[1]?.body))).toEqual({
    current_password: 'hunter22',
    code: '123456',
  });
});

test('a failed status read keeps the passkey list and offers an optional code when adding', async () => {
  stubWebAuthn();
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [laptop] }),
    'GET /users/2fa/status': () => ({
      ok: false,
      body: { error: { code: 'INTERNAL_ERROR', message: 'status down' } },
    }),
  });
  renderCard();

  expect(await screen.findByText('Laptop')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Add a passkey' }));
  const dialog = await screen.findByRole('dialog');
  const code = await within(dialog).findByLabelText('Verification or recovery code (optional)');
  expect(code).not.toBeRequired();
  expect(within(dialog).getByLabelText('Current password *')).toBeInTheDocument();
});

test('a missing-code response reveals a required, focused code field and keeps the typed code', async () => {
  stubWebAuthn();
  let attempts = 0;
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'GET /users/2fa/status': () => ({
      ok: false,
      body: { error: { code: 'INTERNAL_ERROR', message: 'status down' } },
    }),
    'POST /webauthn/register/begin': () => {
      attempts += 1;
      if (attempts === 1) {
        return {
          ok: false,
          body: {
            error: {
              code: 'MISSING_FIELD',
              message: "Required field 'code' is missing",
              details: { field: 'code' },
            },
          },
        };
      }
      return creationOptionsWire;
    },
    'POST /webauthn/register/finish': () => ({
      id: 'p1',
      name: 'Laptop',
      created_at: 'x',
      recovery_codes: [],
    }),
  });
  renderCard();
  await screen.findByText('No passkeys yet.');

  fireEvent.click(screen.getByRole('button', { name: 'Add a passkey' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('Current password *'), {
    target: { value: 'hunter22' },
  });
  const optional = await within(dialog).findByLabelText('Verification or recovery code (optional)');
  fireEvent.change(optional, { target: { value: '654321' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Verify and continue' }));

  const required = await within(dialog).findByLabelText('Verification or recovery code *');
  expect(required).toBeRequired();
  expect(required).toHaveValue('654321');
  await waitFor(() => expect(required).toHaveFocus());

  fireEvent.click(within(dialog).getByRole('button', { name: 'Verify and continue' }));
  expect(await screen.findByText('Passkey added.')).toBeInTheDocument();
  const begins = fetchMock.mock.calls.filter(([url]) => String(url).includes('register/begin'));
  expect(JSON.parse(String(begins[1]?.[1]?.body))).toMatchObject({ code: '654321' });
});

test('while the device prompt is open, Add is disabled and says it is waiting', async () => {
  let release: () => void = () => {};
  const pending = new Promise<void>((resolve) => {
    release = resolve;
  });
  stubWebAuthn({ create: () => pending.then(() => fakeAttestation()) });
  mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => ({
      id: 'p1',
      name: 'Laptop',
      created_at: 'x',
      recovery_codes: [],
    }),
  });
  renderCard();
  await screen.findByText('No passkeys yet.');

  await addWithPassword();

  const waiting = await screen.findByRole('button', {
    name: 'Waiting for your device...',
    hidden: true,
  });
  expect(waiting).toBeDisabled();

  release();
  expect(await screen.findByText('Passkey added.')).toBeInTheDocument();
  expect(await screen.findByRole('button', { name: 'Add a passkey' })).toBeEnabled();
});

async function openRecoveryCodes() {
  stubWebAuthn();
  mockFetch({
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => ({
      ...laptop,
      recovery_codes: ['AAAA-1111', 'BBBB-2222'],
    }),
  });
  renderCard();
  await screen.findByText('No passkeys yet.');
  await addWithPassword();
}

// --- copy feedback (issue #4436) --------------------------------------------

test.each(['working', 'unavailable', 'denied'] as const)(
  'recovery codes are copied and confirmed when the clipboard is %s',
  async (mode) => {
    const copied = installClipboard(mode);
    await openRecoveryCodes();
    focusAndClick(await screen.findByRole('button', { name: 'Copy all codes' }));

    expect(await screen.findByRole('button', { name: 'Copied!' })).toBeInTheDocument();
    expect(copied).toEqual(['AAAA-1111\nBBBB-2222']);
    expect(screen.queryByText("Couldn't copy to clipboard")).not.toBeInTheDocument();
  },
);

test('recovery codes that cannot be copied show an error, never "Copied!"', async () => {
  const copied = installClipboard('broken');
  await openRecoveryCodes();
  focusAndClick(await screen.findByRole('button', { name: 'Copy all codes' }));

  expect(await screen.findByText("Couldn't copy to clipboard")).toBeInTheDocument();
  expect(screen.queryByText('Copied!')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copied!' })).not.toBeInTheDocument();
  expect(copied).toEqual([]);
});
