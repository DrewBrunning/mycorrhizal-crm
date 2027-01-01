import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import App from './App';
import { AppThemeProvider } from './AppThemeProvider';
import { apiFetch } from './api/client';
import type { DashboardResponse } from './api/dashboard';
import { searchAll } from './api/search';
import { notifySessionExpired, onSessionRestored } from './api/sessionExpiry';
import {
  type FetchedUserInfo,
  fetchAndCacheUserInfo,
  isAdmin,
  loginUser,
  logoutAndRedirect,
  USER_INFO_CHANGED_EVENT,
} from './auth';
import SessionExpiredGate from './components/SessionExpiredGate';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import i18n from './i18n/config';
import { SETTINGS_AREAS } from './settingsAreas';
import { expectValidAriaReferences } from './testSupport/a11y';
import { expectNoA11yViolations } from './testSupport/axe';
import { DEFAULT_THEME_ID, getThemeDefinition } from './themes';

// Stub the lazy-load target so these tests exercise only App's wiring to it
// (#2448), not the entity pages' own data fetching.
vi.mock('./entityPages', () => ({
  EntitiesPage: () => <h1>Entities list stub</h1>,
  EntityDetailPage: () => <h1>Entity detail stub</h1>,
}));

// Mirrors index.tsx's real provider composition -- App itself doesn't
// include these, they're only added at the root render call, so any routed
// page that reaches into their context (e.g. useAnnouncer()) needs the same
// wrapping here to render at all.
afterEach(() => {
  cleanup();
  localStorage.clear();
  window.history.replaceState({}, '', '/');
  // Keep the module-scope data router in sync with the reset URL, so this
  // file's not-found test cannot leak its location into later App tests.
  window.dispatchEvent(new PopStateEvent('popstate'));
  vi.clearAllMocks();
  // @ts-expect-error -- restore jsdom's "no matchMedia" default
  delete window.matchMedia;
});

vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return {
    ...actual,
    isAdmin: vi.fn(),
    loginUser: vi.fn(),
    fetchAndCacheUserInfo: vi.fn().mockResolvedValue(null),
    logoutAndRedirect: vi.fn().mockResolvedValue(undefined),
  };
});

// This file asserts the shell (routing, nav, layout), not page data. Some
// routes it renders still mount data-loading components (e.g. /settings/data
// mounts ContactFieldSettings + CustomFieldsSettings), and a real fetch that
// settles after the test environment has been torn down makes React dispatch a
// state update with no `window` -- Vitest then fails the whole file on the
// unhandled rejection even though every test passed (#2283 nightly). Reject
// immediately instead: callers take their normal error path within the test,
// nothing reaches the network, and no request can outlive the environment.
vi.mock('./api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/client')>();
  return {
    ...actual,
    apiFetch: vi.fn().mockRejectedValue(new Error('test: network disabled')),
  };
});

// The logged-in shell lands on the dashboard, which fires its own fetches on
// mount; stub them so the nav-entry tests are deterministic and quiet.
vi.mock('./api/dashboard', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/dashboard')>();
  const empty: DashboardResponse = {
    birthdays: [],
    random_contacts: [],
    upcoming_reminders: [],
    overdue: [],
    favorites: [],
    reach_out_suggestions: [],
    contact_sync_conflicts: [],
    data_decay_overdue: [],
    birthdays_total: 0,
    upcoming_reminders_total: 0,
    overdue_total: 0,
    reach_out_suggestions_total: 0,
    contact_sync_conflicts_total: 0,
    data_decay_overdue_total: 0,
    contacts_total: 0,
    favorites_total: 0,
    reminders_due_week_total: 0,
  };
  return { ...actual, getDashboard: vi.fn().mockResolvedValue(empty) };
});
vi.mock('./api/occasionObligations', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/occasionObligations')>();
  return {
    ...actual,
    getUpcomingOccasions: vi.fn().mockResolvedValue({ occasions: [], days: 30 }),
  };
});
// Standing shares (#2292): the nav badge reads the pending count; default none.
vi.mock('./api/shareGrants', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/shareGrants')>();
  return {
    ...actual,
    getShareGrantNotifications: vi.fn().mockResolvedValue({ pending_count: 0, notifications: [] }),
    listIncomingShareGrants: vi
      .fn()
      .mockResolvedValue({ share_grants: [], next_cursor: '', limit: 25 }),
    listShareBlocks: vi.fn().mockResolvedValue([]),
    acceptShareGrant: vi.fn(),
  };
});
vi.mock('./api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/circles')>();
  return { ...actual, listCircles: vi.fn().mockResolvedValue({ circles: [] }) };
});
// The AppBar search is covered in components/GlobalSearch.test.tsx; here
// searchAll only needs to be quiet.
vi.mock('./api/search', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/search')>();
  return {
    ...actual,
    searchAll: vi
      .fn()
      .mockResolvedValue({ query: '', contacts: [], notes: [], activities: [], entities: [] }),
  };
});

function renderApp() {
  return render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <App />
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
}

// AppContent only renders the drawer (and the admin nav items inside it) once
// a token exists, so plant a cached user_info row for the logged-in shell.
function setLoggedInUser(isAdminValue: boolean) {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'alice', is_admin: isAdminValue }),
  );
}

// #3289: the shared account-menu trigger/contents used by every width.
function openAccountMenu() {
  const trigger = screen.getByRole('button', { name: i18n.t('app.accountMenu') });
  trigger.focus();
  fireEvent.click(trigger);
  return { trigger, menu: screen.getByRole('menu') };
}

test('the shell starts with a skip link and exposes one valid main landmark', () => {
  setLoggedInUser(false);
  renderApp();

  const skip = screen.getByRole('link', { name: i18n.t('nav.skipToContent') });
  expect(skip).toHaveAttribute('href', '#main-content');
  expect(document.getElementById('main-content')).not.toBeNull();
  expect(document.querySelectorAll('main')).toHaveLength(1);

  // Bypass block (WCAG 2.4.1): the skip link must be the first focusable thing,
  // not merely present somewhere after the navigation.
  const focusable = document.querySelectorAll(
    'a[href], button, input, select, textarea, [tabindex]:not([tabindex="-1"])',
  );
  expect(focusable[0]).toBe(skip);

  expect(screen.getByRole('navigation', { name: 'Main navigation' })).toBeInTheDocument();
  expectValidAriaReferences(document.body);
});

test('a storage event for user_info refreshes the signed-in state', async () => {
  renderApp();
  expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();

  act(() => {
    window.dispatchEvent(new StorageEvent('storage', { key: 'other' }));
  });
  expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();

  act(() => {
    setLoggedInUser(false);
    window.dispatchEvent(new StorageEvent('storage', { key: 'user_info' }));
  });
  expect(await screen.findByRole('navigation', { name: 'Main navigation' })).toBeInTheDocument();
});

// #3289: one account menu at every breakpoint; the standalone Logout button is
// gone. The menu carries Settings, Data, Send feedback and Logout; #3892 moved
// the admin entry from Users to Administration.
test.each([1280, 600, 375])(
  'the account menu is available at %ipx and no standalone Logout remains (#3289)',
  (width) => {
    setViewportWidth(width);
    vi.mocked(isAdmin).mockReturnValue(false);
    setLoggedInUser(false);
    renderApp();

    expect(screen.queryByRole('button', { name: i18n.t('app.logout') })).not.toBeInTheDocument();

    const { trigger, menu } = openAccountMenu();
    expect(trigger).toHaveAttribute('aria-haspopup', 'menu');
    expect(trigger).toHaveAttribute('aria-expanded', 'true');
    expect(within(menu).getByRole('menuitem', { name: i18n.t('nav.profile') })).toHaveAttribute(
      'href',
      '/settings',
    );
    expect(within(menu).getByRole('menuitem', { name: i18n.t('nav.data') })).toHaveAttribute(
      'href',
      '/settings/data',
    );
    expect(
      within(menu).queryByRole('menuitem', { name: i18n.t('nav.users') }),
    ).not.toBeInTheDocument();
    expect(
      within(menu).queryByRole('menuitem', {
        name: i18n.t('settings.sections.administration.title'),
      }),
    ).not.toBeInTheDocument();

    const feedback = within(menu).getByRole('menuitem', {
      name: (accessibleName: string) => accessibleName.startsWith(i18n.t('app.sendFeedback')),
    });
    expect(feedback).toHaveAttribute(
      'href',
      'https://github.com/DrewBrunning/mycorrhizal-crm/issues/new',
    );
    expect(feedback).toHaveAttribute('target', '_blank');
    expect(feedback).toHaveAttribute('rel', 'noopener noreferrer');
    expect(within(menu).getByRole('menuitem', { name: i18n.t('app.logout') })).toBeInTheDocument();
  },
);

test('the account menu offers Settings, Data and Administration to an admin (#3892)', () => {
  setViewportWidth(1280);
  vi.mocked(isAdmin).mockReturnValue(true);
  setLoggedInUser(true);
  renderApp();

  const { menu } = openAccountMenu();
  expect(within(menu).getByRole('menuitem', { name: i18n.t('nav.profile') })).toHaveAttribute(
    'href',
    '/settings',
  );
  expect(within(menu).getByRole('menuitem', { name: i18n.t('nav.data') })).toHaveAttribute(
    'href',
    '/settings/data',
  );
  expect(
    within(menu).getByRole('menuitem', {
      name: i18n.t('settings.sections.administration.title'),
    }),
  ).toHaveAttribute('href', '/settings/administration');
  expect(
    within(menu).queryByRole('menuitem', { name: i18n.t('nav.users') }),
  ).not.toBeInTheDocument();
});

test('Escape closes the account menu and returns focus to its trigger (#3289)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setLoggedInUser(false);
  renderApp();

  const { trigger, menu } = openAccountMenu();
  fireEvent.keyDown(menu, { key: 'Escape', code: 'Escape' });

  await waitFor(() => expect(screen.queryByRole('menu')).not.toBeInTheDocument());
  await waitFor(() => expect(trigger).toHaveFocus());
});

test('Logout in the account menu closes it and clears the session (#3289)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setLoggedInUser(false);
  renderApp();

  const { menu } = openAccountMenu();
  fireEvent.click(within(menu).getByRole('menuitem', { name: i18n.t('app.logout') }));

  await waitFor(() => expect(vi.mocked(logoutAndRedirect)).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(screen.queryByRole('menu')).not.toBeInTheDocument());
});

// #3355: additive section labels over the existing order (PROVISIONAL grouping,
// recorded on #3146): Daily / Explore / Plan & groups / Manage.
test('the sidebar groups destinations under section labels in the existing order (#3355)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setLoggedInUser(false);
  renderApp();

  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  const sections = within(nav)
    .getAllByRole('list')
    .filter((list) => list.hasAttribute('aria-labelledby') && list.closest('li') === null);
  const outline = sections.map((list) => [
    document.getElementById(list.getAttribute('aria-labelledby') as string)?.textContent,
    ...Array.from(list.querySelectorAll(':scope > li > a')).map((a) => a.textContent),
  ]);
  expect(outline).toEqual([
    ['Daily', 'Dashboard', 'Contacts', 'Activities', 'Notes'],
    ['Explore', 'Network', 'Map'],
    ['Plan & groups', 'Occasions', 'Households', 'Circles & Tags', 'Organisations, Places & Pets'],
    ['Manage', 'Sharing', 'Audit Log', 'Data', 'Trash', 'Settings'],
  ]);
});

test('section labels add no heading, no second landmark and no list-semantics break (#3355)', () => {
  setLoggedInUser(false);
  renderApp();

  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  expect(within(nav).queryAllByRole('heading')).toHaveLength(0);
  expect(screen.getAllByRole('navigation')).toHaveLength(1);
  // Labels are plain text, not list children; separators between sections are hidden.
  for (const list of Array.from(nav.querySelectorAll('ul[aria-labelledby]'))) {
    for (const child of Array.from(list.children)) expect(child.tagName).toBe('LI');
  }
  const separators = Array.from(nav.querySelectorAll('hr'));
  expect(separators).toHaveLength(3);
  for (const hr of separators) expect(hr).toHaveAttribute('aria-hidden', 'true');
});

test('an unknown URL renders the not-found page instead of silently landing on the dashboard', () => {
  setLoggedInUser(false);
  window.history.pushState({}, '', '/definitely-not-a-route');
  // The data router is created at module scope; notify it of the new URL the
  // same way a browser Back/Forward would.
  window.dispatchEvent(new PopStateEvent('popstate'));

  renderApp();

  expect(screen.getByRole('heading', { level: 1, name: 'Page Not Found' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Go to contacts' })).toHaveAttribute('href', '/contacts');
  expect(screen.getByRole('link', { name: 'Go to dashboard' })).toHaveAttribute('href', '/');
  expect(document.title).toBe('Page Not Found · Mycorrhizal CRM');
});

test.each([
  ['/entities', 'Entities list stub'],
  ['/entities/1', 'Entity detail stub'],
])('%s lazy-loads its page from the shared entityPages chunk', async (path, heading) => {
  setLoggedInUser(false);
  window.history.pushState({}, '', path);
  window.dispatchEvent(new PopStateEvent('popstate'));

  renderApp();

  expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();
});

test('renders the signed-out app shell', () => {
  renderApp();
  expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();
});

test('a non-admin user does not see admin destinations in the drawer', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setLoggedInUser(false);

  renderApp();

  // Admin-only destinations are hidden from non-admins.
  expect(screen.queryByText('Administration')).not.toBeInTheDocument();
  expect(screen.queryByText('System Status')).not.toBeInTheDocument();
  expect(screen.queryByText('System Events')).not.toBeInTheDocument();
  expect(screen.queryByText('Users')).not.toBeInTheDocument();
  // A non-admin destination is still there.
  expect(screen.getAllByText('Contacts').length).toBeGreaterThan(0);
});

test('an admin sees the Administration group in the drawer', () => {
  vi.mocked(isAdmin).mockReturnValue(true);
  setLoggedInUser(true);

  visit('/settings');

  expect(navLink('Administration')).toHaveAttribute('href', '/settings/administration');
  expect(navLink('Settings')).toHaveAttribute('aria-current', 'page');
});

test('typing a search query shows the clear button, which resets the query', () => {
  setLoggedInUser(false);
  renderApp();

  const searchBox = screen.getByPlaceholderText('Search…');
  fireEvent.change(searchBox, { target: { value: 'alice' } });

  const clearButton = screen.getByRole('button', { name: 'Clear' });
  expect(clearButton).toBeInTheDocument();

  fireEvent.click(clearButton);

  expect((searchBox as HTMLInputElement).value).toBe('');
  expect(screen.queryByRole('button', { name: 'Clear' })).not.toBeInTheDocument();
});

// #960 / #2174: the AppBar search, mounted in the real shell. A slow response
// for an abandoned query must not overwrite the newer query's grouped results.
test('a stale AppBar search response does not clobber a newer query (#960)', async () => {
  setLoggedInUser(false);
  vi.useFakeTimers();
  try {
    let resolveSlow!: (v: Awaited<ReturnType<typeof searchAll>>) => void;
    const slowJo = new Promise<Awaited<ReturnType<typeof searchAll>>>((r) => {
      resolveSlow = r;
    });
    vi.mocked(searchAll)
      .mockReturnValueOnce(slowJo)
      .mockResolvedValueOnce({
        query: 'john',
        contacts: [{ id: 1, uid: 'u1', firstname: 'John', lastname: 'Smith' }],
        notes: [],
        activities: [],
        entities: [],
      });

    renderApp();
    const searchBox = screen.getByPlaceholderText('Search…');

    fireEvent.focus(searchBox);
    fireEvent.change(searchBox, { target: { value: 'jo' } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(300);
    });
    fireEvent.change(searchBox, { target: { value: 'john' } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(300);
    });
    expect(screen.getByText('John Smith')).toBeInTheDocument();

    await act(async () => {
      resolveSlow({
        query: 'jo',
        contacts: [{ id: 2, uid: 'u2', firstname: 'Joanna', lastname: 'Doe' }],
        notes: [],
        activities: [],
        entities: [],
      });
    });
    expect(screen.queryByText('Joanna Doe')).not.toBeInTheDocument();
    expect(screen.getByText('John Smith')).toBeInTheDocument();
  } finally {
    vi.useRealTimers();
  }
});

// #1792: the brand logo used to sit after </nav>, outside every landmark, so
// axe's `region` rule flagged it on every route. It must live inside the
// navigation landmark.
test('the sidebar brand logo is inside the main navigation landmark (#1792)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setLoggedInUser(false);

  renderApp();

  const logo = screen.getByRole('img', { name: 'Mycorrhizal CRM' });
  const nav = logo.closest('nav');
  expect(nav).not.toBeNull();
  expect(nav).toHaveAttribute('aria-label', 'Main navigation');
});

// Issue #1915: with the shell served from the service worker cache but the API
// unreachable, the app must say it is offline.
test('shows the offline banner when the browser is offline', () => {
  const original = Object.getOwnPropertyDescriptor(window.navigator, 'onLine');
  Object.defineProperty(window.navigator, 'onLine', { configurable: true, value: false });
  try {
    setLoggedInUser(false);
    renderApp();

    expect(screen.getByText(i18n.t('app.offline.banner'))).toBeInTheDocument();
  } finally {
    if (original) Object.defineProperty(window.navigator, 'onLine', original);
  }
});

// Issue #1917: a pushState navigation must move focus off the activated link
// to the new page's heading, so assistive technology announces the new screen.
test('a client-side navigation moves focus to the new page heading', async () => {
  setLoggedInUser(false);
  renderApp();

  const contactsLinks = screen.getAllByRole('link', { name: 'Contacts' });
  fireEvent.click(contactsLinks[0]);

  await waitFor(() =>
    expect(document.activeElement).toBe(
      screen.getByRole('heading', { level: 1, name: 'Contacts' }),
    ),
  );
});

// #2154: Settings (/settings) is a path prefix of Data (/settings/data); the
// drawer must mark only the most specific matching destination as current.
function currentNavPaths(): string[] {
  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  return Array.from(nav.querySelectorAll('a[aria-current="page"]')).map(
    (a) => a.getAttribute('href') ?? '',
  );
}

function visit(path: string) {
  setLoggedInUser(false);
  window.history.pushState({}, '', path);
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
}

test('at /settings/data only the Data nav item is current', () => {
  visit('/settings/data');
  expect(currentNavPaths()).toEqual(['/settings/data']);
});

test('at /settings only the Settings nav item is current', () => {
  visit('/settings');
  expect(currentNavPaths()).toEqual(['/settings']);
});

test('a /settings/<other> route with no nav item of its own keeps Settings current', () => {
  visit('/settings/security');
  expect(currentNavPaths()).toEqual(['/settings']);
});

test('/api-tokens redirects to /settings/account', async () => {
  visit('/api-tokens');
  await waitFor(() => expect(window.location.pathname).toBe('/settings/account'));
});

test('a path that merely shares a string prefix with a nav item is not current for it', () => {
  visit('/contacts-archive');
  expect(currentNavPaths()).toEqual([]);
});

function navLinkMaybe(label: string): HTMLElement | undefined {
  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  return Array.from(nav.querySelectorAll('a')).find((a) => a.textContent === label);
}

function navLink(label: string): HTMLElement {
  const link = navLinkMaybe(label);
  if (!link) throw new Error(`no nav link ${label}`);
  return link;
}

function groupLinks(name: string): HTMLElement[] {
  const toggle = screen.getByRole('button', { name: `${name} sub-pages` });
  const group = document.getElementById(toggle.getAttribute('aria-controls') as string);
  if (!group) throw new Error(`no ${name} nav group`);
  return Array.from(group.querySelectorAll('a'));
}

function visitAs(path: string, admin: boolean) {
  vi.mocked(isAdmin).mockReturnValue(admin);
  setLoggedInUser(admin);
  window.history.pushState({}, '', path);
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
}

// #3892: Settings holds only the configuration groups from ADR 0050 §6;
// Sharing, Audit log, Data and Entities are top-level destinations.
test('the open Settings group lists only the member settings groups (#3892)', () => {
  visitAs('/settings', false);
  const labels = groupLinks('Settings').map((a) => a.textContent);
  expect(labels).toEqual(
    SETTINGS_AREAS.filter((area) => !area.adminOnly).map((area) => i18n.t(area.titleKey)),
  );
  for (const oldChild of [
    'Shares',
    'Shared with Me',
    'Shared by Me',
    'Audit Log',
    'Data',
    'Organisations, Places & Pets',
    'Users',
    'System Events',
    'System Status',
  ]) {
    expect(labels).not.toContain(oldChild);
  }
});

test('an admin Settings group lists all eight settings groups in order (#3892)', () => {
  visitAs('/settings', true);
  expect(groupLinks('Settings').map((a) => a.textContent)).toEqual(
    SETTINGS_AREAS.map((area) => i18n.t(area.titleKey)),
  );
});

test.each(SETTINGS_AREAS.filter((area) => !area.adminOnly))(
  '$path makes $id the only current page and highlights Settings (#3892)',
  (area) => {
    visitAs(area.path, false);
    const title = i18n.t(area.titleKey);
    expect(currentNavPaths()).toEqual([area.path]);
    expect(navLink(title)).toHaveAttribute('aria-current', 'page');
    expect(navLink(title)).toHaveClass('Mui-selected');
    expect(navLink('Settings')).toHaveClass('Mui-selected');
    expect(navLink('Settings')).toHaveAttribute('aria-current', 'true');
    expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
  },
);

test.each([
  ['/shares', 'Sharing'],
  ['/audit', 'Audit Log'],
  ['/settings/data', 'Data'],
  ['/entities', 'Organisations, Places & Pets'],
  ['/trash', 'Trash'],
])('%s is a top-level page and does not highlight Settings (#3892)', (path, label) => {
  visitAs(path, false);
  expect(currentNavPaths()).toEqual([path]);
  expect(navLink(label)).toHaveAttribute('aria-current', 'page');
  expect(navLink(label)).toHaveClass('Mui-selected');
  expect(navLink('Settings')).not.toHaveClass('Mui-selected');
  expect(navLink('Settings')).not.toHaveAttribute('aria-current');
  if (path === '/shares') {
    expect(screen.getByRole('button', { name: 'Sharing sub-pages' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
  } else {
    expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
      'aria-expanded',
      'false',
    );
  }
});

test.each([
  ['/shared-with-me', 'Shared with Me'],
  ['/shared-by-me', 'Shared by Me'],
])('%s highlights and opens Sharing without highlighting Settings (#3892)', (path, label) => {
  visitAs(path, false);
  expect(currentNavPaths()).toEqual([path]);
  expect(navLink(label)).toHaveAttribute('aria-current', 'page');
  expect(navLink(label)).toHaveClass('Mui-selected');
  expect(navLink('Sharing')).toHaveClass('Mui-selected');
  expect(navLink('Sharing')).toHaveAttribute('aria-current', 'true');
  expect(screen.getByRole('button', { name: 'Sharing sub-pages' })).toHaveAttribute(
    'aria-expanded',
    'true',
  );
  expect(navLink('Settings')).not.toHaveClass('Mui-selected');
  expect(navLink('Settings')).not.toHaveAttribute('aria-current');
  expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
    'aria-expanded',
    'false',
  );
});

test.each(['/settings/administration', '/users', '/system-events', '/system-status'])(
  '%s marks Administration as the only current page under Settings (#3892)',
  (path) => {
    visitAs(path, true);
    const title = i18n.t('settings.sections.administration.title');
    expect(currentNavPaths()).toEqual(['/settings/administration']);
    expect(navLink(title)).toHaveAttribute('aria-current', 'page');
    expect(navLink(title)).toHaveClass('Mui-selected');
    expect(navLink('Settings')).toHaveClass('Mui-selected');
    expect(navLink('Settings')).toHaveAttribute('aria-current', 'true');
    expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
      'aria-expanded',
      'true',
    );
  },
);

// #3970, #4435: a direct visit to an Administration page by a non-admin ends on
// the dashboard. The page never mounts, so it neither flashes nor sends an
// admin-only request.
const ADMIN_PAGES = [
  ['/settings/administration', 'Administration'],
  ['/system-events', 'System Events'],
  ['/users', 'User Management'],
  ['/system-status', 'System Status'],
] as const;

// The request each page sends on mount; /settings/administration sends none.
const ADMIN_PAGE_REQUESTS: Record<string, string> = {
  '/system-events': '/admin/system-events?',
  '/users': '/admin/users?',
  '/system-status': '/admin/system-status',
};

// Every h1 that was attached or detached from here on, however briefly: a page
// that mounts and then navigates away is gone before a query could see it.
function recordPageHeadings(): () => string[] {
  const seen: string[] = [];
  const collect = (records: MutationRecord[]) => {
    for (const record of records) {
      for (const node of [...record.addedNodes, ...record.removedNodes]) {
        if (!(node instanceof Element)) continue;
        const headings = node.matches('h1') ? [node] : [...node.querySelectorAll('h1')];
        seen.push(...headings.map((h) => h.textContent));
      }
    }
  };
  const observer = new MutationObserver(collect);
  observer.observe(document.body, { childList: true, subtree: true });
  return () => {
    collect(observer.takeRecords());
    observer.disconnect();
    return seen;
  };
}

function adminRequests(): string[] {
  return vi
    .mocked(apiFetch)
    .mock.calls.map(([url]) => String(url))
    .filter((url) => url.includes('/admin/'));
}

function currentUrl(): string {
  return window.location.pathname + window.location.search + window.location.hash;
}

test.each(ADMIN_PAGES)(
  'TC1: a non-admin opening %s lands on the dashboard without the page mounting (#3970)',
  async (path, heading) => {
    const stopRecording = recordPageHeadings();
    visitAs(path, false);

    expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
    expect(currentUrl()).toBe('/');
    expect(currentNavPaths()).toEqual(['/']);
    const headings = stopRecording();
    expect(headings).toContain('Dashboard');
    expect(headings).not.toContain(heading);
    expect(adminRequests()).toEqual([]);
  },
);

test.each(
  ADMIN_PAGES.flatMap(([path]) => [`${path}/`, `${path}?severity=error`, `${path}#events`]),
)('TC1: a non-admin opening %s lands on exactly / (#3970)', async (url) => {
  visitAs(url, false);
  expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
  expect(currentUrl()).toBe('/');
});

// Alerts, toasts and live-region text on the dashboard after opening `path` as a non-admin.
async function dashboardNotices(path: string): Promise<string[]> {
  visitAs(path, false);
  expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
  // AnnouncerContext speaks 50 ms after it is asked to; wait past that.
  await act(() => new Promise((resolve) => setTimeout(resolve, 100)));
  expect(currentUrl()).toBe('/');
  return [...screen.queryAllByRole('alert'), ...screen.queryAllByRole('status')]
    .map((region) => region.textContent)
    .filter((text) => text !== '');
}

test.each(ADMIN_PAGES)(
  'TC1: the redirect from %s shows nothing that opening / does not (#3970)',
  async (path) => {
    const direct = await dashboardNotices('/');
    cleanup();
    expect(await dashboardNotices(path)).toEqual(direct);
  },
);

test.each(ADMIN_PAGES)(
  'TC2: an admin opening %s stays there, query string included, and sees the page (#3970)',
  async (path, heading) => {
    visitAs(`${path}?severity=error`, true);
    expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();
    expect(currentUrl()).toBe(`${path}?severity=error`);
    const request = ADMIN_PAGE_REQUESTS[path];
    if (request) {
      // Also proves adminRequests() sees this page's calls, so TC1's empty list means something.
      expect(adminRequests()).toContainEqual(expect.stringContaining(request));
    } else {
      const cards = within(screen.getByRole('main')).getAllByRole('link');
      expect(cards.map((link) => link.getAttribute('href'))).toEqual([
        '/users',
        '/system-events',
        '/system-status',
      ]);
    }
  },
);

test.each(ADMIN_PAGES)(
  'TC3: Back after the redirect from %s returns to the page before it (#3970)',
  async (path) => {
    window.history.pushState({}, '', '/contacts');
    visitAs(path, false);
    expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
    expect(currentUrl()).toBe('/');

    act(() => window.history.back());
    expect(await screen.findByRole('heading', { level: 1, name: 'Contacts' })).toBeInTheDocument();
    expect(currentUrl()).toBe('/contacts');
  },
);

// Returning from SSO there is no cached user yet: the login page shows at the
// requested URL until /users/me answers, and only then is the role known.
async function visitBeforeRoleLoads(path: string): Promise<(admin: boolean) => Promise<void>> {
  const actual = await vi.importActual<typeof import('./auth')>('./auth');
  vi.mocked(isAdmin).mockImplementation(actual.isAdmin);
  let resolveUser: (user: FetchedUserInfo) => void = () => {};
  vi.mocked(fetchAndCacheUserInfo).mockReturnValueOnce(
    new Promise((resolve) => {
      resolveUser = resolve;
    }),
  );
  sessionStorage.setItem('oidc_pending', '1');
  window.history.pushState({}, '', path);
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
  return async (admin) => {
    await act(async () => {
      setLoggedInUser(admin);
      resolveUser({ user_id: 1, username: 'alice', is_admin: admin });
    });
  };
}

test.each(ADMIN_PAGES)(
  'an admin whose role loads after opening %s is not sent away (#3970)',
  async (path, heading) => {
    const loadRole = await visitBeforeRoleLoads(path);
    expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();
    expect(currentUrl()).toBe(path);

    const stopRecording = recordPageHeadings();
    await loadRole(true);
    expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();
    expect(currentUrl()).toBe(path);
    expect(stopRecording()).not.toContain('Dashboard');
  },
);

test.each(ADMIN_PAGES)(
  'a non-admin whose role loads after opening %s never sees the page (#3970)',
  async (path, heading) => {
    const loadRole = await visitBeforeRoleLoads(path);
    expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();

    const stopRecording = recordPageHeadings();
    await loadRole(false);
    expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
    expect(currentUrl()).toBe('/');
    expect(stopRecording()).not.toContain(heading);
    expect(adminRequests()).toEqual([]);
  },
);

test.each(ADMIN_PAGES)(
  'a signed-out visitor to %s gets the login page at that URL (#3970)',
  (path) => {
    vi.mocked(isAdmin).mockReturnValue(false);
    window.history.pushState({}, '', path);
    window.dispatchEvent(new PopStateEvent('popstate'));
    renderApp();
    // The URL is kept: it is where the visitor is returned to after signing in.
    expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();
    expect(currentUrl()).toBe(path);
    expect(adminRequests()).toEqual([]);
  },
);

test.each(ADMIN_PAGES)(
  'an admin who loses the role while on %s is sent to the dashboard (#4435)',
  async (path, heading) => {
    visitAs(path, true);
    expect(await screen.findByRole('heading', { level: 1, name: heading })).toBeInTheDocument();

    vi.mocked(isAdmin).mockReturnValue(false);
    act(() => {
      setLoggedInUser(false);
      window.dispatchEvent(new Event(USER_INFO_CHANGED_EVENT));
    });

    expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();
    expect(currentUrl()).toBe('/');
    expect(screen.queryByRole('heading', { level: 1, name: heading })).not.toBeInTheDocument();
  },
);

test('a non-admin sees no Administration link in the drawer or account menu (#3892)', () => {
  visitAs('/contacts', false);
  const title = i18n.t('settings.sections.administration.title');
  expect(navLinkMaybe(title)).toBeUndefined();
  const { menu } = openAccountMenu();
  expect(within(menu).queryByRole('menuitem', { name: title })).not.toBeInTheDocument();
});

test('Settings does not highlight on an unrelated route and its group starts collapsed', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/contacts');
  expect(navLink('Settings')).not.toHaveClass('Mui-selected');
  expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
    'aria-expanded',
    'false',
  );
});

// #3867: clicking a group label navigates to the group's own page and also
// opens its child list; the chevron remains the only toggle that does not
// navigate.
test('the Settings label navigates and opens the group (#3867)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  const toggle = screen.getByRole('button', { name: 'Settings sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');

  fireEvent.click(navLink('Settings'));
  await waitFor(() => expect(window.location.pathname).toBe('/settings'));
  expect(navLink('Settings')).toHaveAttribute('aria-current', 'page');
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
});

test('the Settings label navigates and opens the group from /contacts (#3892)', async () => {
  visitAs('/contacts', false);
  const toggle = screen.getByRole('button', { name: 'Settings sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');

  fireEvent.click(navLink('Settings'));
  await waitFor(() => expect(window.location.pathname).toBe('/settings'));
  expect(navLink('Settings')).toHaveAttribute('aria-current', 'page');
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
});

test('the Sharing label navigates to /shares and opens its children (#3892)', async () => {
  visitAs('/contacts', false);
  const toggle = screen.getByRole('button', { name: 'Sharing sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');

  fireEvent.click(navLink('Sharing'));
  await waitFor(() => expect(window.location.pathname).toBe('/shares'));
  expect(navLink('Sharing')).toHaveAttribute('aria-current', 'page');
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
});

test('a direct load of /settings expands the Settings group (#3867)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/settings');
  expect(navLink('Settings')).toHaveAttribute('aria-current', 'page');
  expect(screen.getByRole('button', { name: 'Settings sub-pages' })).toHaveAttribute(
    'aria-expanded',
    'true',
  );
});

test('the Settings chevron collapses the group without navigating (#3867)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/settings');
  const toggle = screen.getByRole('button', { name: 'Settings sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'true');

  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(window.location.pathname).toBe('/settings');
  expect(navLink('Settings')).toHaveAttribute('aria-current', 'page');

  // Clicking the label again does not change the pathname, so the manual close
  // sticks; changing the path re-derives the default and opens the group.
  fireEvent.click(navLink('Settings'));
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(navLink('Contacts'));
  await waitFor(() => expect(window.location.pathname).toBe('/contacts'));
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(navLink('Settings'));
  await waitFor(() => expect(window.location.pathname).toBe('/settings'));
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
});

test('leaving Settings closes the group again (#3867)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/settings');
  const toggle = screen.getByRole('button', { name: 'Settings sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'true');

  fireEvent.click(navLink('Contacts'));
  await waitFor(() => expect(window.location.pathname).toBe('/contacts'));
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
});

test('tapping the Settings label in the mobile drawer closes it and opens /settings (#3867)', async () => {
  setViewportWidth(375);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  const nav = openMobileDrawerNav();
  const settingsLink = nav.querySelector('a[href="/settings"]');
  if (!settingsLink) throw new Error('no Settings link in the mobile drawer');
  fireEvent.click(settingsLink);

  await waitFor(() => expect(window.location.pathname).toBe('/settings'));
  await waitFor(() => expect(document.getElementById('mobile-nav-drawer')).toBeNull());
});

test('the Settings chevron opens and closes its sub-pages without navigating (#3892)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/contacts');
  const toggle = screen.getByRole('button', { name: 'Settings sub-pages' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
  expect(navLink('Appearance')).toHaveAttribute('href', '/settings/appearance');
  expect(window.location.pathname).toBe('/contacts');
  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(window.location.pathname).toBe('/contacts');
});

test('Sharing and Settings can be opened independently with their chevrons (#3892)', () => {
  visitAs('/contacts', false);
  const sharing = screen.getByRole('button', { name: 'Sharing sub-pages' });
  const settings = screen.getByRole('button', { name: 'Settings sub-pages' });
  fireEvent.click(sharing);
  fireEvent.click(settings);
  expect(sharing).toHaveAttribute('aria-expanded', 'true');
  expect(settings).toHaveAttribute('aria-expanded', 'true');
  fireEvent.click(sharing);
  expect(sharing).toHaveAttribute('aria-expanded', 'false');
  expect(settings).toHaveAttribute('aria-expanded', 'true');
});

test('the Administration Settings child is absent for non-admins and present for admins (#3892)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/settings');
  expect(navLinkMaybe('Administration')).toBeUndefined();
  expect(groupLinks('Settings').map((a) => a.textContent)).not.toContain('Administration');
  cleanup();
  visitAs('/settings', true);
  expect(navLink('Administration')).toHaveAttribute('href', '/settings/administration');
});

test('browser Back and Forward keep the highlight in step with the URL', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/audit');
  expect(currentNavPaths()).toEqual(['/audit']);
  expect(navLink('Audit Log')).toHaveClass('Mui-selected');
  fireEvent.click(navLink('Data'));
  await waitFor(() => expect(currentNavPaths()).toEqual(['/settings/data']));
  await act(async () => {
    window.history.back();
    await new Promise((r) => setTimeout(r, 50));
  });
  await waitFor(() => expect(currentNavPaths()).toEqual(['/audit']));
  expect(navLink('Audit Log')).toHaveClass('Mui-selected');
  expect(navLink('Settings')).not.toHaveClass('Mui-selected');
});

// Standing shares (#2292, ADR 0042 decision 11): the recipient's pending count
// is a badge on the "Shared with Me" entry, with an accessible name.
test('the Shared with me nav entry carries the pending-share badge', async () => {
  const { getShareGrantNotifications } = await import('./api/shareGrants');
  vi.mocked(getShareGrantNotifications).mockResolvedValue({ pending_count: 3, notifications: [] });
  setLoggedInUser(false);
  // On the page itself the Sharing group is open, so the one badge is on the child.
  window.history.pushState({}, '', '/shared-with-me');
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
  const badge = await screen.findByLabelText('3 shares waiting for your answer');
  expect(badge.closest('a')).toHaveAttribute('href', '/shared-with-me');
});

test('no badge when nothing is pending', async () => {
  const { getShareGrantNotifications } = await import('./api/shareGrants');
  vi.mocked(getShareGrantNotifications).mockResolvedValue({ pending_count: 0, notifications: [] });
  setLoggedInUser(false);
  window.history.pushState({}, '', '/settings');
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
  await screen.findByRole('navigation', { name: 'Main navigation' });
  expect(screen.queryByLabelText(/waiting for your answer/)).toBeNull();
});

// #2690: the Sharing group is collapsed on every page but its own, so the
// "Shared with Me" badge inside it was never visible. The collapsed Sharing
// parent carries the count; the child badge takes over once the group opens.
const PENDING_ONE = '1 share waiting for your answer';
const PENDING_TWO = '2 shares waiting for your answer';

async function setPending(count: number) {
  const { getShareGrantNotifications } = await import('./api/shareGrants');
  vi.mocked(getShareGrantNotifications).mockResolvedValue({
    pending_count: count,
    notifications: [],
  });
}

function setPhoneViewport(phone: boolean) {
  window.matchMedia = ((query: string) => ({
    matches: phone && query.includes('max-width'),
    media: query,
    onchange: null,
    addEventListener: () => {},
    removeEventListener: () => {},
    addListener: () => {},
    removeListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia;
}

// #2692: below the sm breakpoint the AppBar has no search box, so it offers a
// button to the results page (which carries its own search field).
test('a phone-width AppBar offers a search button that opens the search page (#2692)', async () => {
  setPhoneViewport(true);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  const link = await screen.findByRole('link', { name: 'Search' });
  expect(link).toHaveAttribute('href', '/search');
  fireEvent.click(link);
  expect(await screen.findByRole('searchbox', { name: 'Search everything' })).toBeInTheDocument();
});

// #3237: the account menu is the in-app route for reporting an accessibility
// barrier. It opens the project's new-issue form in a new tab, and its
// accessible name says so.
test('the account menu offers Send feedback as a new-tab link (#3237)', async () => {
  setPhoneViewport(true);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');

  fireEvent.click(await screen.findByRole('button', { name: 'Account' }));
  const item = await screen.findByRole('menuitem', { name: /Send feedback/ });
  expect(item).toHaveAttribute(
    'href',
    'https://github.com/DrewBrunning/mycorrhizal-crm/issues/new',
  );
  expect(item).toHaveAttribute('target', '_blank');
  expect(item).toHaveAttribute('rel', 'noopener noreferrer');
  expect(item).toHaveAccessibleName(/opens in a new tab/);
});

function visibleBadges(name: string): HTMLElement[] {
  return screen.queryAllByRole('img', { name, hidden: true }).filter((el) => {
    try {
      expect(el).toBeVisible();
      return true;
    } catch {
      return false;
    }
  });
}

test('two pending shares show one visible badge on the collapsed Sharing group, which links to /shares (#2690, #3892)', async () => {
  await setPending(2);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/contacts');
  await waitFor(() => expect(visibleBadges(PENDING_TWO)).toHaveLength(1));
  const link = visibleBadges(PENDING_TWO)[0].closest('a');
  expect(link).toHaveAttribute('href', '/shares');
  expect(link).toHaveTextContent('Sharing');
  expect(screen.getByRole('button', { name: 'Sharing sub-pages' })).toHaveAttribute(
    'aria-expanded',
    'false',
  );
});

test('opening Sharing moves the badge onto Shared with me, never two at once (#2690, #3892)', async () => {
  await setPending(2);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/contacts');
  await waitFor(() => expect(visibleBadges(PENDING_TWO)).toHaveLength(1));
  fireEvent.click(screen.getByRole('button', { name: 'Sharing sub-pages' }));
  await waitFor(() =>
    expect(visibleBadges(PENDING_TWO)[0]?.closest('a')).toHaveAttribute('href', '/shared-with-me'),
  );
  expect(visibleBadges(PENDING_TWO)).toHaveLength(1);
  expect(window.location.pathname).toBe('/contacts');
});

// #2906: the IconButton's aria-label used to override the Badge's role="img"
// name, so the pending count was visible but never announced. The button name
// now carries the count and the decorative badge is hidden from AT.
test('the phone hamburger names the pending-share count and hides the badge (#2906)', async () => {
  setPhoneViewport(true);
  await setPending(1);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  const toggle = await screen.findByRole('button', {
    name: 'Open navigation, 1 share waiting for your answer',
  });
  expect(toggle).toBeInTheDocument();
  const badge = toggle.querySelector('.MuiBadge-badge');
  expect(badge).toHaveAttribute('aria-hidden', 'true');
  expect(toggle.querySelector('[role="img"]')).toBeNull();
});

test('the phone hamburger keeps the plain name when nothing is pending (#2906)', async () => {
  setPhoneViewport(true);
  await setPending(0);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  expect(await screen.findByRole('button', { name: 'Open navigation' })).toBeInTheDocument();
  expect(
    screen.queryByRole('button', {
      name: 'Open navigation, 0 shares waiting for your answer',
    }),
  ).toBeNull();
});

// #2712: the drawer toggle had a hard-coded English name and no state.
test('the drawer toggle is named, reports its expanded state and controls the drawer (#2712)', async () => {
  setPhoneViewport(true);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  const toggle = await screen.findByRole('button', { name: 'Open navigation' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(toggle).not.toHaveAttribute('aria-controls');
  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
  expect(toggle).toHaveAttribute('aria-controls', 'mobile-nav-drawer');
  expect(document.getElementById('mobile-nav-drawer')).not.toBeNull();
});

test('the closed phone drawer toggle does not dangle aria-controls', async () => {
  setPhoneViewport(true);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');

  const toggle = await screen.findByRole('button', { name: 'Open navigation' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expectValidAriaReferences(document.body);
  expect(toggle).not.toHaveAttribute('aria-controls');

  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
  const controls = toggle.getAttribute('aria-controls');
  expect(controls).toBe('mobile-nav-drawer');
  const drawer = document.getElementById(controls as string);
  expect(drawer).not.toBeNull();
  expectValidAriaReferences(document.body);

  fireEvent.keyDown(drawer as HTMLElement, { key: 'Escape', code: 'Escape' });
  await waitFor(() => expect(document.getElementById('mobile-nav-drawer')).toBeNull());
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(toggle).not.toHaveAttribute('aria-controls');
  expectValidAriaReferences(document.body);
});

test('the drawer toggle name follows the UI language (#2712)', async () => {
  setPhoneViewport(true);
  vi.mocked(isAdmin).mockReturnValue(false);
  await i18n.changeLanguage('de');
  try {
    visit('/');
    expect(await screen.findByRole('button', { name: 'Navigation öffnen' })).toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

// #2691: answering a share on /shared-with-me does not navigate, so the badge
// must be re-read when the page reports a mutation.
test('answering a pending share lowers the nav badge without navigating (#2691)', async () => {
  const shares = await import('./api/shareGrants');
  const grant = (id: string, label: string) => ({
    id,
    from_username: 'bob',
    entity_type: 'contact' as const,
    label,
    sections: [],
    status: 'pending' as const,
    expires_at: null,
    responded_at: null,
    created_at: '2026-01-01T00:00:00Z',
  });
  vi.mocked(shares.listIncomingShareGrants).mockResolvedValue({
    share_grants: [grant('g1', 'Board game night'), grant('g2', 'Book club')],
    next_cursor: '',
    limit: 25,
  } as never);
  vi.mocked(shares.listShareBlocks).mockResolvedValue([]);
  vi.mocked(shares.acceptShareGrant).mockResolvedValue({
    ...grant('g1', 'Board game night'),
    status: 'active',
  } as never);
  vi.mocked(shares.getShareGrantNotifications)
    .mockResolvedValueOnce({ pending_count: 2, notifications: [] })
    .mockResolvedValue({ pending_count: 1, notifications: [] });
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/shared-with-me');
  expect(
    await screen.findByRole('img', { name: '2 shares waiting for your answer' }),
  ).toBeVisible();
  fireEvent.click(await screen.findByRole('button', { name: /^Accept Board game night/ }));
  expect(await screen.findByRole('img', { name: PENDING_ONE })).toBeVisible();
  expect(window.location.pathname).toBe('/shared-with-me');
});

// #3100: the current nav link is marked by more than colour (WCAG 1.4.1): the
// theme's opaque action.selected colour plus a 3px inline-start bar in
// primary.main, declared as border-inline-start (forced-colours mode drops
// box-shadows; jsdom aliases border-left onto the logical property, so the
// declaration itself is read). jsdom has no matchMedia: the shell is light.
test('the current nav link shows the inline-start bar and the selected colour (#3100)', () => {
  visit('/settings');
  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  const current = nav.querySelector('a[aria-current="page"]');
  const other = nav.querySelector('a[href="/contacts"]');
  if (!current || !other) throw new Error('nav links not rendered');
  const roles = getThemeDefinition(DEFAULT_THEME_ID).tokens.light;
  const selected = (roles as unknown as { action?: { selected?: string } }).action?.selected;
  const rgb = (hex: string) =>
    `rgb(${[1, 3, 5].map((i) => Number.parseInt(hex.slice(i, i + 2), 16)).join(', ')})`;

  const s = getComputedStyle(current);
  expect(selected, 'no generated action.selected token').toMatch(/^#[0-9A-Fa-f]{6}$/);
  expect(s.backgroundColor).toBe(rgb(selected ?? '#000000'));
  expect(s.getPropertyValue('border-inline-start-width')).toBe('3px');
  expect(s.getPropertyValue('border-inline-start-color')).toBe(rgb(roles.primary.main));

  const declared = Array.from(document.styleSheets)
    .flatMap((sheet) => Array.from(sheet.cssRules))
    .filter((rule): rule is CSSStyleRule => rule instanceof CSSStyleRule)
    .filter((rule) => {
      try {
        return current.matches(rule.selectorText);
      } catch {
        return false;
      }
    })
    .map((rule) => rule.cssText)
    .join('\n');
  expect(declared).toMatch(/border-inline-start/);

  // Selecting a link does not move its content.
  const offset = (el: Element) => {
    const cs = getComputedStyle(el);
    return (
      Number.parseFloat(cs.getPropertyValue('border-inline-start-width') || '0') +
      Number.parseFloat(cs.paddingLeft || '0')
    );
  };
  expect(offset(current)).toBe(offset(other));
});

// --- #3048: pinned sidebar search, Ctrl/⌘+K, slim top bar -------------------

// A viewport of `width` CSS px: evaluates the min-/max-width clauses MUI's
// breakpoint queries use (`(min-width:900px)`, `(max-width:599.95px)`).
function setViewportWidth(width: number) {
  window.matchMedia = ((query: string) => {
    const min = /min-width:\s*([\d.]+)px/.exec(query);
    const max = /max-width:\s*([\d.]+)px/.exec(query);
    const matches = (!min || width >= Number(min[1])) && (!max || width <= Number(max[1]));
    return {
      matches,
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
      dispatchEvent: () => false,
    };
  }) as unknown as typeof window.matchMedia;
}

const SEARCH_LABEL = 'Search everything';

test('at 1280px the permanent navigation landmark holds the search field, above the nav list (#3048)', () => {
  setViewportWidth(1280);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/contacts');

  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  const search = within(nav).getByRole('combobox', { name: SEARCH_LABEL });
  const firstNavLink = within(nav).getAllByRole('link')[0];
  // DOCUMENT_POSITION_FOLLOWING: the nav list comes after the search field.
  expect(search.compareDocumentPosition(firstNavLink) & Node.DOCUMENT_POSITION_FOLLOWING).toBe(
    Node.DOCUMENT_POSITION_FOLLOWING,
  );
  expect(search).toHaveAttribute('aria-keyshortcuts', 'Control+K Meta+K');
  expect(within(nav).getByText(/^(Ctrl K|⌘ K)$/)).toBeInTheDocument();

  // One search field only: the top bar no longer carries one, nor the brand
  // title (the brand mark lives in the sidebar).
  const banner = screen.getByRole('banner');
  expect(within(banner).queryByRole('combobox')).toBeNull();
  expect(within(banner).queryByRole('link', { name: i18n.t('app.title') })).toBeNull();
  expect(
    within(banner).getByRole('button', { name: i18n.t('app.accountMenu') }),
  ).toBeInTheDocument();
  expect(within(banner).queryByRole('button', { name: i18n.t('app.logout') })).toBeNull();
  expect(screen.getAllByRole('combobox', { name: SEARCH_LABEL })).toHaveLength(1);

  // The document model holds: one banner, one navigation, one main.
  expect(screen.getAllByRole('banner')).toHaveLength(1);
  expect(screen.getAllByRole('navigation')).toHaveLength(1);
  expect(screen.getAllByRole('main')).toHaveLength(1);
  expectValidAriaReferences(document.body);
});

test('at 1280px Ctrl+K focuses the sidebar search field (#3048)', () => {
  setViewportWidth(1280);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true });
  const nav = screen.getByRole('navigation', { name: 'Main navigation' });
  expect(within(nav).getByRole('combobox', { name: SEARCH_LABEL })).toHaveFocus();
});

test('at 600px no navigation landmark exists until the hamburger opens it; search stays in the top bar (#3048)', async () => {
  setViewportWidth(600);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');

  // Not merely hidden: jsdom ignores media conditions, so a CSS-hidden drawer
  // would still be in the tree. `hidden: true` proves none is mounted.
  expect(screen.queryAllByRole('navigation', { hidden: true })).toHaveLength(0);
  const banner = screen.getByRole('banner');
  const search = within(banner).getByRole('combobox', { name: SEARCH_LABEL });
  // The brand title stays in the bar below `md`.
  expect(within(banner).getByRole('link', { name: i18n.t('app.title') })).toBeInTheDocument();

  fireEvent.keyDown(document.body, { key: 'k', metaKey: true });
  expect(search).toHaveFocus();

  fireEvent.click(screen.getByRole('button', { name: 'Open navigation' }));
  // jsdom applies the temporary drawer's `md: none` media rule regardless of
  // width (the #2712 test above meets the same thing), so query inside the
  // opened paper with hidden nodes included.
  const paper = document.getElementById('mobile-nav-drawer');
  expect(paper).not.toBeNull();
  const nav = within(paper as HTMLElement).getByRole('navigation', {
    name: 'Main navigation',
    hidden: true,
  });
  // Below `md` the drawer is unchanged: no second search field inside it.
  expect(within(nav).queryByRole('combobox', { hidden: true })).toBeNull();
});

test('below sm Ctrl+K opens the search page (#3048)', async () => {
  setViewportWidth(375);
  vi.mocked(isAdmin).mockReturnValue(false);
  visit('/');
  expect(screen.queryByRole('combobox', { name: SEARCH_LABEL })).toBeNull();
  fireEvent.keyDown(document.body, { key: 'k', ctrlKey: true });
  expect(await screen.findByRole('searchbox', { name: 'Search everything' })).toBeInTheDocument();
  expect(window.location.pathname).toBe('/search');
});

// --- #3356: mobile drawer and bar parity ------------------------------------

// The drawer's destinations in document order, with each section divider as a
// `---` entry and each section label as `# label`, so order, dividers and
// labels are all compared.
function drawerOutline(nav: HTMLElement): string[] {
  return Array.from(nav.querySelectorAll('hr, [data-nav-section-label], li')).flatMap((el) => {
    if (el.tagName === 'HR') return ['---'];
    if (el.hasAttribute('data-nav-section-label')) return [`# ${el.textContent}`];
    const link = el.querySelector(':scope > a');
    return link ? [`${link.textContent}|${link.getAttribute('href')}`] : [];
  });
}

function openMobileDrawerNav(): HTMLElement {
  fireEvent.click(screen.getByRole('button', { name: 'Open navigation' }));
  const paper = document.getElementById('mobile-nav-drawer') as HTMLElement;
  return within(paper).getByRole('navigation', { name: 'Main navigation', hidden: true });
}

test.each([375, 600])(
  'the %ipx drawer lists the same destinations, order and dividers as the 1280px sidebar (#3356)',
  (width) => {
    vi.mocked(isAdmin).mockReturnValue(true);
    setViewportWidth(1280);
    visit('/settings');
    const desktop = drawerOutline(screen.getByRole('navigation', { name: 'Main navigation' }));
    cleanup();

    setViewportWidth(width);
    visit('/settings');
    const mobile = drawerOutline(openMobileDrawerNav());
    expect(desktop.length).toBeGreaterThan(8);
    expect(desktop).toContain('---');
    expect(desktop).toContain('# Daily');
    expect(mobile).toEqual(desktop);
  },
);

test.each([375, 600, 1280])(
  'no standalone Logout in the %ipx bar; the account menu carries it (#3356)',
  (width) => {
    vi.mocked(isAdmin).mockReturnValue(false);
    setViewportWidth(width);
    visit('/');
    const banner = screen.getByRole('banner');
    expect(within(banner).queryByRole('button', { name: i18n.t('app.logout') })).toBeNull();
    fireEvent.click(within(banner).getByRole('button', { name: i18n.t('app.accountMenu') }));
    expect(screen.getByRole('menuitem', { name: i18n.t('app.logout') })).toBeInTheDocument();
  },
);

test('at 375px the bar keeps Contacts and Notes as the only primary icon links, with no section title (#3356)', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setViewportWidth(375);
  visit('/contacts');
  const banner = screen.getByRole('banner');
  const names = within(banner)
    .getAllByRole('link')
    .map((a) => a.getAttribute('aria-label'))
    // The brand link is unnamed by aria-label and hidden below `sm` by CSS.
    .filter((n) => n !== null);
  expect(names).toEqual(['Contacts', 'Notes', 'Search']);
  // The bar names no current section: no heading inside it.
  expect(within(banner).queryByRole('heading')).toBeNull();
});

test('the mobile drawer adds no second navigation landmark or heading (#3356)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setViewportWidth(375);
  visit('/');
  const before = screen.getAllByRole('heading', { hidden: true }).length;
  openMobileDrawerNav();
  expect(screen.getAllByRole('navigation', { hidden: true })).toHaveLength(1);
  expect(screen.getAllByRole('heading', { hidden: true })).toHaveLength(before);
  expectValidAriaReferences(document.body);
  await expectNoA11yViolations(document.getElementById('mobile-nav-drawer') as HTMLElement);
});

test('closing the mobile drawer with Escape returns focus to the hamburger (#3356)', async () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  setViewportWidth(375);
  visit('/');
  const trigger = screen.getByRole('button', { name: 'Open navigation' });
  trigger.focus();
  fireEvent.click(trigger);
  const paper = document.getElementById('mobile-nav-drawer') as HTMLElement;
  fireEvent.keyDown(paper, { key: 'Escape', code: 'Escape' });
  await waitFor(() => expect(document.getElementById('mobile-nav-drawer')).toBeNull());
  await waitFor(() => expect(trigger).toHaveFocus());
});

test('nav labels observe resizes, ellipsize when truncated, and keep the full aria-label', () => {
  setViewportWidth(1280);
  vi.mocked(isAdmin).mockReturnValue(false);
  const scrollWidth = vi.spyOn(Element.prototype, 'scrollWidth', 'get').mockReturnValue(0);
  const clientWidth = vi.spyOn(Element.prototype, 'clientWidth', 'get').mockReturnValue(100);
  const callbacks: Array<() => void> = [];
  const observe = vi.fn();
  const disconnect = vi.fn();
  class ResizeObserverStub {
    constructor(callback: ResizeObserverCallback) {
      callbacks.push(() => callback([], this as unknown as ResizeObserver));
    }
    observe = observe;
    unobserve = vi.fn();
    disconnect = disconnect;
  }
  vi.stubGlobal('ResizeObserver', ResizeObserverStub);
  try {
    visit('/');
    const link = screen.getByRole('link', { name: 'Contacts' });
    const label = within(link).getByText('Contacts');
    expect(label.style.overflow).toBe('hidden');
    expect(label.style.whiteSpace).toBe('normal');
    expect(observe).toHaveBeenCalledWith(label);

    scrollWidth.mockReturnValue(200);
    act(() =>
      callbacks.forEach((callback) => {
        callback();
      }),
    );

    expect(label.style.textOverflow).toBe('ellipsis');
    expect(label.style.whiteSpace).toBe('nowrap');
    expect(link).toHaveAttribute('aria-label', 'Contacts');

    cleanup();
    expect(disconnect).toHaveBeenCalled();
  } finally {
    cleanup();
    scrollWidth.mockRestore();
    clientWidth.mockRestore();
    vi.unstubAllGlobals();
  }
});

test('re-authenticating as a different user reloads at / and drops the old drafts (#4150)', async () => {
  setLoggedInUser(true);
  vi.mocked(isAdmin).mockReturnValue(true);
  sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"A draft"}');
  vi.mocked(loginUser).mockImplementation(async () => {
    localStorage.setItem(
      'user_info',
      JSON.stringify({ user_id: 2, username: 'bob', is_admin: false }),
    );
    return {};
  });
  const restored = vi.fn();
  const offRestored = onSessionRestored(restored);

  render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <SessionExpiredGate />
            <App />
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
  expect(await screen.findByRole('heading', { level: 1, name: 'Dashboard' })).toBeInTheDocument();

  act(() => notifySessionExpired('blocking'));
  const identifier = await screen.findByLabelText(/username or email/i);
  fireEvent.change(identifier, { target: { value: 'bob' } });
  fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });

  const originalLocation = window.location;
  const fakeLocation = { replace: vi.fn(), href: '' } as unknown as Location;
  Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
  try {
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(fakeLocation.replace).toHaveBeenCalledWith('/'));
    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(restored).not.toHaveBeenCalled();
    expect(loginUser).toHaveBeenCalledWith('bob', 'secret123');
  } finally {
    offRestored();
    Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
  }
});

// #4579: the app installs focus recovery for every control it renders.
test('a control that lost focus while disabled gets it back', async () => {
  renderApp();
  const button = await screen.findByRole('button', { name: i18n.t('login.loginButton') });

  button.focus();
  button.setAttribute('disabled', '');
  await act(async () => {});
  button.blur();
  expect(button).not.toHaveFocus();
  button.removeAttribute('disabled');

  await waitFor(() => expect(button).toHaveFocus());
});
