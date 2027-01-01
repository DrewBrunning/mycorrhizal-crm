import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import { logoutAndRedirect } from '../auth';
import { SnackbarProvider } from '../context/SnackbarContext';
import { formatDateTime } from '../timeFormat';
import SessionsSettings from './SessionsSettings';

vi.mock('../auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../auth')>();
  return { ...actual, logoutAndRedirect: vi.fn() };
});

const logoutAndRedirectMock = vi.mocked(logoutAndRedirect);

beforeEach(() => {
  logoutAndRedirectMock.mockReset();
  logoutAndRedirectMock.mockResolvedValue(undefined);
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.unstubAllGlobals();
});

type MockResponse = unknown | { body: unknown; ok?: boolean };

function mockFetchByUrl(
  handlers: Record<string, (method: string, init?: RequestInit) => MockResponse>,
) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = (init?.method || 'GET').toUpperCase();
      for (const [pattern, respond] of Object.entries(handlers)) {
        const [pMethod, pUrl] = pattern.includes(' ') ? pattern.split(' ') : ['', pattern];
        if (url.includes(pUrl) && (!pMethod || pMethod === method)) {
          const result = await respond(method, init);
          const body =
            result && typeof result === 'object' && 'body' in result ? result.body : result;
          const ok = result && typeof result === 'object' && 'ok' in result ? !!result.ok : true;
          return {
            ok,
            json: async () => body,
            text: async () => JSON.stringify(body),
          };
        }
      }
      throw new Error(`unexpected fetch: ${method} ${url}`);
    }),
  );
}

const twoSessions = {
  sessions: [
    {
      id: 'sid-current',
      created_at: '2026-09-01T10:00:00Z',
      last_seen_at: '2026-09-09T09:00:00Z',
      expires_at: '2026-09-13T10:00:00Z',
      user_agent:
        'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/153.0.0.0 Safari/537.36',
      ip: '203.0.113.4',
      current: true,
    },
    {
      id: 'sid-phone',
      created_at: '2026-09-05T08:00:00Z',
      last_seen_at: '2026-09-08T20:00:00Z',
      expires_at: '2026-09-17T08:00:00Z',
      user_agent:
        'Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1',
      ip: '198.51.100.9',
      current: false,
    },
  ],
};

test('shows a human-readable device name with the raw user-agent in a tooltip', async () => {
  mockFetchByUrl({ 'GET /sessions': () => twoSessions });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  const label = await screen.findByText('Chrome 153 on Linux');
  // #2536: the device description is derived from the user-agent, which the
  // Tooltip also copies into aria-label -- data, never translatable copy.
  expect(label).toHaveAttribute('data-user-content');
  expect(screen.queryByText(/Mozilla\/5\.0/)).not.toBeInTheDocument();
  fireEvent.mouseOver(label);
  const tooltip = await screen.findByRole('tooltip');
  expect(tooltip).toHaveTextContent(/Mozilla\/5\.0 .*HeadlessChrome\/153/);
});

test('an unparseable user-agent falls back to Unknown device but keeps the raw string in a tooltip', async () => {
  mockFetchByUrl({
    'GET /sessions': () => ({
      sessions: [
        {
          ...twoSessions.sessions[0],
          user_agent: 'Some Completely Unknown Agent/1.0',
        },
      ],
    }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  const label = await screen.findByText('Unknown device');
  fireEvent.mouseOver(label);
  const tooltip = await screen.findByRole('tooltip');
  expect(tooltip).toHaveTextContent('Some Completely Unknown Agent/1.0');
});

test('lists sessions and marks the current one', async () => {
  mockFetchByUrl({ 'GET /sessions': () => twoSessions });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Active sessions')).toBeInTheDocument());
  expect(screen.getByText('Chrome 153 on Linux')).toBeInTheDocument();
  expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument();
  expect(screen.getByText('This device')).toBeInTheDocument();
});

// #196 (audit gap n-1): the section title rendered <h6>, jumping the settings
// heading order h2 -> h6 between its sibling sections. It must be an <h2> like
// TwoFactorSettings / WebhooksSettings.
test('section title is a level-2 heading', async () => {
  mockFetchByUrl({ 'GET /sessions': () => twoSessions });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(screen.getByRole('heading', { level: 2, name: 'Active sessions' })).toBeInTheDocument(),
  );
});

test('revoking a session calls the API and refetches', async () => {
  const getHandler = vi.fn(() => twoSessions);
  const delHandler = vi.fn(() => ({ message: 'Session revoked' }));
  mockFetchByUrl({
    'GET /sessions': getHandler,
    'GET /auth/device/grants': () => ({ device_grants: [] }),
    'DELETE /sessions/sid-phone': delHandler,
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument());

  const phoneRow = screen.getByText('Safari 17 on iPhone').closest('tr') as HTMLElement;
  fireEvent.click(within(phoneRow).getByRole('button', { name: /^Revoke / }));

  await waitFor(() => expect(delHandler).toHaveBeenCalledTimes(1));
  // one initial load + one refetch after the revoke
  await waitFor(() => expect(getHandler).toHaveBeenCalledTimes(2));
});

test('revoking the current session clears local auth and navigates away', async () => {
  const getHandler = vi.fn(() => twoSessions);
  const delHandler = vi.fn(() => ({ message: 'Session revoked' }));
  mockFetchByUrl({
    'GET /sessions': getHandler,
    'DELETE /sessions/sid-current': delHandler,
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Chrome 153 on Linux')).toBeInTheDocument());
  const currentRow = screen.getByText('Chrome 153 on Linux').closest('tr') as HTMLElement;
  fireEvent.click(within(currentRow).getByRole('button', { name: 'Sign out' }));

  await waitFor(() => expect(delHandler).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  // The revoked current session is not listed again (which would 401).
  expect(getHandler).toHaveBeenCalledTimes(1);
  expect(screen.queryByText('Signed out on this device')).not.toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('a failed revoke of the current session keeps the user signed in and shows the error', async () => {
  mockFetchByUrl({
    'GET /sessions': () => twoSessions,
    'DELETE /sessions/sid-current': () => ({
      ok: false,
      body: { error: 'could not revoke' },
    }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Chrome 153 on Linux')).toBeInTheDocument());
  const currentRow = screen.getByText('Chrome 153 on Linux').closest('tr') as HTMLElement;
  fireEvent.click(within(currentRow).getByRole('button', { name: 'Sign out' }));

  expect(await screen.findByText('could not revoke')).toBeInTheDocument();
  expect(logoutAndRedirectMock).not.toHaveBeenCalled();
  expect(localStorage.getItem('user_info')).not.toBeNull();
});

// #3271: with more than one non-current session every action was named
// "Revoke", so a screen-reader/voice user could not tell them apart. Each
// button must expose the device and last-seen time in its accessible name.
test('every non-current session has a distinct Revoke name naming its device and last seen', async () => {
  const sessions = {
    sessions: [
      twoSessions.sessions[0],
      twoSessions.sessions[1],
      {
        ...twoSessions.sessions[1],
        id: 'sid-tablet',
        last_seen_at: '2026-09-07T12:34:00Z',
        user_agent:
          'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:130.0) Gecko/20100101 Firefox/130.0',
      },
    ],
  };
  mockFetchByUrl({ 'GET /sessions': () => sessions });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  const revokeButtons = await screen.findAllByRole('button', {
    name: /^Revoke /,
  });
  expect(revokeButtons).toHaveLength(2);
  const names = revokeButtons.map((button) => button.getAttribute('aria-label') ?? '');
  expect(new Set(names).size).toBe(2);
  expect(names[0]).toContain('Safari 17 on iPhone');
  expect(names[0]).toContain(formatDateTime(new Date('2026-09-08T20:00:00Z')));
  expect(names[1]).toContain('Firefox');
  expect(names[1]).toContain(formatDateTime(new Date('2026-09-07T12:34:00Z')));
});

test('sessions sharing a device and last-seen minute still get distinct Revoke names', async () => {
  // Repeated logins from the same browser produce identical device and
  // last-seen text. The second row gets a session number so its name is unique.
  const sessions = {
    sessions: [
      twoSessions.sessions[0],
      twoSessions.sessions[1],
      {
        ...twoSessions.sessions[1],
        id: 'sid-phone-2',
      },
    ],
  };
  mockFetchByUrl({ 'GET /sessions': () => sessions });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  const revokeButtons = await screen.findAllByRole('button', {
    name: /^Revoke /,
  });
  expect(revokeButtons).toHaveLength(2);
  const names = revokeButtons.map((button) => button.getAttribute('aria-label') ?? '');
  expect(new Set(names).size).toBe(2);
  expect(names[1]).toContain('Safari 17 on iPhone');
  expect(names[1]).toContain('(session 2)');
});

test('"log out all other devices" revokes the rest and refetches', async () => {
  const getHandler = vi.fn(() => twoSessions);
  const delAllHandler = vi.fn(() => ({
    message: 'Other sessions revoked',
    revoked: 1,
  }));
  mockFetchByUrl({
    'GET /sessions': getHandler,
    'DELETE /sessions': delAllHandler,
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Log out all other devices' }));

  await waitFor(() => expect(delAllHandler).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(getHandler).toHaveBeenCalledTimes(2));
  expect(await screen.findByText('1 other session revoked')).toBeInTheDocument();
});

test('the button is hidden and the unknown-device fallback shows for a lone session', async () => {
  mockFetchByUrl({
    'GET /sessions': () => ({
      sessions: [{ ...twoSessions.sessions[0], user_agent: '', ip: '' }],
    }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Unknown device')).toBeInTheDocument());
  expect(
    screen.queryByRole('button', { name: 'Log out all other devices' }),
  ).not.toBeInTheDocument();
});

test('shows an error alert when the list fails to load', async () => {
  mockFetchByUrl({
    'GET /sessions': () => ({
      ok: false,
      body: { error: 'sessions are down' },
    }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  // The refresh() catch branch surfaces the failure as an inline Alert.
  expect(await screen.findByText('sessions are down')).toBeInTheDocument();
  expect(screen.queryByText('Active sessions')).toBeInTheDocument(); // card still renders
});

test('renders the empty state when there are no sessions', async () => {
  mockFetchByUrl({ 'GET /sessions': () => ({ sessions: [] }) });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText('No active sessions')).toBeInTheDocument();
});

test('surfaces a snackbar error when revoking fails', async () => {
  mockFetchByUrl({
    'GET /sessions': () => twoSessions,
    'GET /auth/device/grants': () => ({ device_grants: [] }),
    'DELETE /sessions/sid-phone': () => ({
      ok: false,
      body: { error: 'nope' },
    }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument());
  const phoneRow = screen.getByText('Safari 17 on iPhone').closest('tr') as HTMLElement;
  fireEvent.click(within(phoneRow).getByRole('button', { name: /^Revoke / }));

  expect(await screen.findByRole('alert')).toBeInTheDocument();
  // the row is still there — the failure didn't wipe the list
  expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument();
});

test('surfaces a snackbar error when "log out others" fails', async () => {
  mockFetchByUrl({
    'GET /sessions': () => twoSessions,
    'DELETE /sessions': () => ({ ok: false, body: { error: 'nope' } }),
  });

  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Log out all other devices' }));

  expect(await screen.findByRole('alert')).toBeInTheDocument();
});

// Issue #4021: a session the server has not linked to a device grant may still
// be able to sign back in with biometrics, so revoking it warns first -- but
// only when the account has an enrolled device at all.
const oneGrant = { device_grants: [{ id: 3, label: 'Pixel' }] };

function renderCard() {
  render(
    <SnackbarProvider>
      <SessionsSettings />
    </SnackbarProvider>,
  );
}

async function clickRevokePhone() {
  await waitFor(() => expect(screen.getByText('Safari 17 on iPhone')).toBeInTheDocument());
  const phoneRow = screen.getByText('Safari 17 on iPhone').closest('tr') as HTMLElement;
  fireEvent.click(within(phoneRow).getByRole('button', { name: /^Revoke / }));
}

test('revoking an unlinked session with enrolled devices warns, then revokes on confirm', async () => {
  const del = vi.fn(() => ({ message: 'Session revoked' }));
  mockFetchByUrl({
    'GET /auth/device/grants': () => oneGrant,
    'GET /sessions': () => twoSessions,
    'DELETE /sessions/sid-phone': del,
  });
  renderCard();
  await clickRevokePhone();

  const dialog = await screen.findByRole('dialog');
  expect(dialog).toHaveTextContent('Biometric sign-in may still work');
  expect(dialog).toHaveTextContent('Enrolled devices');
  expect(del).not.toHaveBeenCalled();

  fireEvent.click(within(dialog).getByRole('button', { name: 'Revoke' }));
  await waitFor(() => expect(del).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
});

test('cancelling the warning revokes nothing', async () => {
  const del = vi.fn(() => ({ message: 'Session revoked' }));
  mockFetchByUrl({
    'GET /auth/device/grants': () => oneGrant,
    'GET /sessions': () => twoSessions,
    'DELETE /sessions/sid-phone': del,
  });
  renderCard();
  await clickRevokePhone();

  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(del).not.toHaveBeenCalled();
});

test('revoking a linked session needs no warning', async () => {
  const del = vi.fn(() => ({ message: 'Session revoked' }));
  const grants = vi.fn(() => oneGrant);
  mockFetchByUrl({
    'GET /auth/device/grants': grants,
    'GET /sessions': () => ({
      sessions: twoSessions.sessions.map((s) => ({
        ...s,
        device_grant_linked: true,
      })),
    }),
    'DELETE /sessions/sid-phone': del,
  });
  renderCard();
  await clickRevokePhone();

  await waitFor(() => expect(del).toHaveBeenCalledTimes(1));
  expect(grants).not.toHaveBeenCalled();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

test('warns when the enrolled devices cannot be checked', async () => {
  mockFetchByUrl({
    'GET /auth/device/grants': () => ({ ok: false, body: { error: 'nope' } }),
    'GET /sessions': () => twoSessions,
  });
  renderCard();
  await clickRevokePhone();

  expect(await screen.findByRole('dialog')).toHaveTextContent('Biometric sign-in may still work');
});

// #4453: revoking unmounts the row (or the "log out others" button) that held
// keyboard focus.
const [currentSession, phoneSession] = twoSessions.sessions;
const tabletSession = {
  ...phoneSession,
  id: 'sid-tablet',
  user_agent: '',
  ip: '192.0.2.1',
};
const laptopSession = {
  ...phoneSession,
  id: 'sid-laptop',
  user_agent: '',
  ip: '192.0.2.2',
};

function mockSessionServer(
  initial: (typeof phoneSession)[],
  {
    fail = false,
    enrolled = false,
    gate,
    grantsGate,
  }: {
    fail?: boolean;
    enrolled?: boolean;
    gate?: Promise<void>;
    grantsGate?: Promise<void>;
  } = {},
) {
  let sessions = [...initial];
  const revoke = (keep: (s: typeof phoneSession) => boolean) => async () => {
    await gate;
    if (fail) return { ok: false, body: { error: 'nope' } };
    const before = sessions.length;
    sessions = sessions.filter(keep);
    return { message: 'ok', revoked: before - sessions.length };
  };
  mockFetchByUrl({
    'GET /auth/device/grants': async () => {
      await grantsGate;
      return enrolled ? oneGrant : { device_grants: [] };
    },
    ...Object.fromEntries(
      initial.map((s) => [`DELETE /sessions/${s.id}`, revoke((x) => x.id !== s.id)]),
    ),
    'DELETE /sessions': revoke((s) => s.current),
    'GET /sessions': () => ({ sessions }),
  });
}

// Rows are found by IP: two of the sessions share the "Unknown device" name.
const rowButton = (ip: string) =>
  within(screen.getByText(ip).closest('tr') as HTMLElement).getByRole('button');

function press(target: HTMLElement) {
  target.focus();
  expect(target).toHaveFocus();
  fireEvent.click(target);
}

const sectionHeading = () => screen.getByRole('heading', { level: 2, name: 'Active sessions' });

test('revoking a session moves focus to the next row, then the previous row', async () => {
  mockSessionServer([currentSession, phoneSession, tabletSession, laptopSession]);
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));
  await waitFor(() => expect(screen.queryByText(phoneSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(rowButton(tabletSession.ip)).toHaveFocus());

  press(rowButton(laptopSession.ip));
  await waitFor(() => expect(screen.queryByText(laptopSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(rowButton(tabletSession.ip)).toHaveFocus());
});

test('revoking the only listed session moves focus to the heading', async () => {
  mockSessionServer([phoneSession]);
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));

  await screen.findByText('No active sessions');
  await waitFor(() => expect(sectionHeading()).toHaveFocus());
});

test('revoking through the biometric warning also hands focus to the next row', async () => {
  mockSessionServer([currentSession, phoneSession, tabletSession], {
    enrolled: true,
  });
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));
  const dialog = await screen.findByRole('dialog');
  press(within(dialog).getByRole('button', { name: 'Revoke' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(screen.queryByText(phoneSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(rowButton(tabletSession.ip)).toHaveFocus());
});

test('"log out all other devices" moves focus to the heading', async () => {
  mockSessionServer([currentSession, phoneSession]);
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(screen.getByRole('button', { name: 'Log out all other devices' }));

  await waitFor(() => expect(screen.queryByText(phoneSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(sectionHeading()).toHaveFocus());
});

test.each([
  ['row revoke', () => rowButton(phoneSession.ip)],
  ['log out others', () => screen.getByRole('button', { name: 'Log out all other devices' })],
])('a failed %s keeps focus on its button', async (_name, target) => {
  let respond = () => {};
  const gate = new Promise<void>((resolve) => {
    respond = resolve;
  });
  mockSessionServer([currentSession, phoneSession, tabletSession], {
    fail: true,
    gate,
  });
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(target());
  // A disabled button cannot hold focus; wait for that before failing (#4511).
  await waitFor(() => expect(document.body).toHaveFocus());
  respond();

  await screen.findByRole('alert');
  await waitFor(() => expect(target()).toBeEnabled());
  expect(target()).toHaveFocus();
});

test('a failed revoke confirmed through the warning returns focus to the row button', async () => {
  let respond = () => {};
  const gate = new Promise<void>((resolve) => {
    respond = resolve;
  });
  mockSessionServer([currentSession, phoneSession], { enrolled: true, fail: true, gate });
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));
  const dialog = await screen.findByRole('dialog');
  press(within(dialog).getByRole('button', { name: 'Revoke' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(document.body).toHaveFocus());
  respond();

  await screen.findByRole('alert');
  await waitFor(() => expect(rowButton(phoneSession.ip)).toHaveFocus());
});

// The current session's "Sign out" is not where focus belongs.
test('revoking the last other session moves focus to the heading', async () => {
  mockSessionServer([currentSession, phoneSession]);
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));

  await waitFor(() => expect(screen.queryByText(phoneSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(sectionHeading()).toHaveFocus());
});

test('a revoke whose refetch fails moves focus to the heading', async () => {
  let revoked = false;
  mockFetchByUrl({
    'GET /auth/device/grants': () => ({ device_grants: [] }),
    [`DELETE /sessions/${phoneSession.id}`]: () => {
      revoked = true;
      return { message: 'ok', revoked: 1 };
    },
    'GET /sessions': () => (revoked ? { ok: false, body: { error: 'nope' } } : twoSessions),
  });
  renderCard();
  await screen.findByText(phoneSession.ip);

  press(rowButton(phoneSession.ip));

  await screen.findByRole('alert', { name: '' });
  await waitFor(() => expect(screen.queryByText(phoneSession.ip)).not.toBeInTheDocument());
  await waitFor(() => expect(sectionHeading()).toHaveFocus());
});

test('cancelling the biometric warning returns focus to the row button', async () => {
  const check = deferred<void>();
  mockSessionServer([currentSession, phoneSession], { enrolled: true, grantsGate: check.promise });
  renderCard();
  await screen.findByText(phoneSession.ip);

  // The button is disabled while the enrolled devices are checked.
  await pressAndLoseFocus(rowButton(phoneSession.ip));
  check.resolve();
  const dialog = await screen.findByRole('dialog');
  press(within(dialog).getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(rowButton(phoneSession.ip)).toHaveFocus());
});
