import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { isPasskeyOfferPending, requestPasskeyOffer } from '../passkeyOffer';
import { creationOptionsWire, stubWebAuthn, unstubWebAuthn } from '../webauthnTestUtils';
import PasskeyEnrollmentOffer from './PasskeyEnrollmentOffer';

// The post-login passkey offer (maintainer spec): shown once after a password
// (or password + code) sign-in, dismissable for now or for good, and enrolling
// through the server's single-use post-login window — so it sends no password.

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 7, username: 'alice', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  sessionStorage.clear();
  unstubWebAuthn();
  vi.unstubAllGlobals();
});

function mockFetch(handlers: Record<string, (init?: RequestInit) => unknown>) {
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${url}`;
    for (const [pattern, respond] of Object.entries(handlers)) {
      const [method, fragment] = pattern.split(' ');
      if (key.startsWith(method) && url.includes(fragment)) {
        const body = respond(init);
        return {
          ok: true,
          status: 200,
          json: async () => body,
          text: async () => JSON.stringify(body),
        };
      }
    }
    throw new Error(`unexpected fetch: ${key}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

function renderOffer() {
  return render(
    <SnackbarProvider>
      <PasskeyEnrollmentOffer />
    </SnackbarProvider>,
  );
}

const offerTitle = 'Sign in faster with a passkey?';

test('renders nothing and fetches nothing without a pending offer', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({});
  renderOffer();
  await Promise.resolve();
  expect(screen.queryByText(offerTitle)).not.toBeInTheDocument();
  expect(fetchMock).not.toHaveBeenCalled();
});

test('appears once after sign-in: the pending flag is consumed', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [] }) });
  requestPasskeyOffer();
  renderOffer();
  expect(await screen.findByText(offerTitle)).toBeInTheDocument();
  expect(isPasskeyOfferPending()).toBe(false);

  cleanup();
  renderOffer();
  await Promise.resolve();
  expect(screen.queryByText(offerTitle)).not.toBeInTheDocument();
});

test('Add enrolls through the post-login window without a password and shows new recovery codes', async () => {
  const { create } = stubWebAuthn();
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({ credentials: [] }),
    'POST /webauthn/register/begin': () => creationOptionsWire,
    'POST /webauthn/register/finish': () => ({
      id: 'p1',
      name: 'Chrome on Linux',
      created_at: '2026-12-09T12:00:00Z',
      recovery_codes: ['AAAAA-BBBBB-CCCCC'],
    }),
  });
  requestPasskeyOffer();
  renderOffer();
  fireEvent.click(await screen.findByRole('button', { name: 'Add a passkey' }));

  expect(await screen.findByText('AAAAA-BBBBB-CCCCC')).toBeInTheDocument();
  expect(create).toHaveBeenCalledTimes(1);
  const begin = fetchMock.mock.calls.find(([u]) => String(u).includes('register/begin'));
  expect(JSON.parse(String(begin?.[1]?.body ?? '{}'))).not.toHaveProperty('current_password');
  fireEvent.click(screen.getByRole('button', { name: 'Done' }));
  await waitFor(() => expect(screen.queryByText(offerTitle)).not.toBeInTheDocument());
});

test('Not now closes the offer without remembering it', async () => {
  stubWebAuthn();
  mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [] }) });
  requestPasskeyOffer();
  renderOffer();
  fireEvent.click(await screen.findByRole('button', { name: 'Not now' }));
  await waitFor(() => expect(screen.queryByText(offerTitle)).not.toBeInTheDocument());

  // The next sign-in offers again.
  cleanup();
  requestPasskeyOffer();
  renderOffer();
  expect(await screen.findByText(offerTitle)).toBeInTheDocument();
});

test("Don't ask again is remembered for this account", async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({ 'GET /webauthn/credentials': () => ({ credentials: [] }) });
  requestPasskeyOffer();
  renderOffer();
  fireEvent.click(await screen.findByRole('button', { name: "Don't ask again" }));
  await waitFor(() => expect(screen.queryByText(offerTitle)).not.toBeInTheDocument());

  cleanup();
  fetchMock.mockClear();
  requestPasskeyOffer();
  renderOffer();
  await Promise.resolve();
  expect(screen.queryByText(offerTitle)).not.toBeInTheDocument();
  expect(fetchMock).not.toHaveBeenCalled();
});

test('is not offered when the account already has a passkey', async () => {
  stubWebAuthn();
  const fetchMock = mockFetch({
    'GET /webauthn/credentials': () => ({
      credentials: [{ id: 'p1', name: 'Laptop', created_at: '2026-01-05T12:00:00Z' }],
    }),
  });
  requestPasskeyOffer();
  renderOffer();
  await waitFor(() => expect(fetchMock).toHaveBeenCalled());
  expect(screen.queryByText(offerTitle)).not.toBeInTheDocument();
});

test('is not offered when the browser has no WebAuthn', async () => {
  const fetchMock = mockFetch({});
  requestPasskeyOffer();
  renderOffer();
  await Promise.resolve();
  expect(screen.queryByText(offerTitle)).not.toBeInTheDocument();
  expect(fetchMock).not.toHaveBeenCalled();
});
