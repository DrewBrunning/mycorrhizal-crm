// e2e/visual.spec.ts
//
// Screenshot-based visual regression for a small, curated set of stable views
// (issue #258): the dashboard, the contacts list, a contact detail page and
// the "Add reminder" dialog, at desktop and phone widths. An unintended
// layout/theme change to any pinned view fails CI as a pixel diff instead of
// shipping silently.
//
// Baselines live next to this file in `visual.spec.ts-snapshots/` and are
// committed to the repository. Regenerate them after an *intentional* visual
// change with:
//
//     npx playwright test visual.spec.ts --update-snapshots
//
// then eyeball the regenerated images (the HTML report / `--ui` shows the
// diff) before committing the new baselines. Snapshot files are suffixed
// `-chromium-linux` — that is CI's platform, and the only suffix that should
// be committed. Regenerating on another OS produces a differently-suffixed
// file; don't delete the committed `-linux` baselines to replace them with
// those.
//
// Keep the surface small (5-10 shots, as the ticket says): every pinned view
// is a baseline the next intentional redesign has to regenerate, so adding a
// shot here is a maintenance commitment.
//
// Why each piece of scaffolding below exists — a visual baseline is only
// worth anything if it renders byte-identically on the machine that generated
// it and in CI, otherwise the gate is noise:
//
//  * Fonts: the app's type stack is a *system* font stack (IBM Plex Sans →
//    Fira Sans → … → sans-serif, see src/theme.ts), so text rendering depends
//    on which fonts the host has installed. A baseline generated on a machine
//    with IBM Plex Sans installed would differ from CI's DejaVu Sans fallback
//    on every single glyph. Rather than chase host font packages, every test
//    registers the app's own primary family (IBM Plex Sans, latin subset,
//    OFL-licensed) as a committed @font-face served by a route interception
//    (fixtures/fonts/), so the identical woff2 renders on every host. The
//    font must actually load before a snapshot — asserted, and waited on, so
//    a broken route fails with a clear message instead of a confusing diff.
//  * Clock: every date the UI renders (birthday ages, reminder dates, the
//    dialog's default date) is pinned with page.clock.setFixedTime so a
//    baseline can never expire on a different day or year.
//  * Data: the dashboard and the contacts list are intercepted with fixed
//    wire responses. The dashboard's "Stay in Touch" column is picked
//    randomly server-side on every load, and the list's rows can be
//    transiently altered by any other spec running under fullyParallel —
//    shared test-user state must never be allowed to move a baseline. The
//    contact-detail and dialog shots use a spec-owned throwaway contact
//    instead (created and deleted by the test), so they stay on the real
//    API path with data nothing else can touch.
//
// The automatic per-test a11y scan (fixtures.ts) still runs after each shot,
// so these views stay double-gated: pixel-identical *and* axe-clean.

import type { Circle, CircleMember } from '../src/api/circles';
import type { Birthday, Contact, ContactCounts, ContactSummaryDTO } from '../src/api/contacts';
import type { DashboardReminder, DashboardResponse } from '../src/api/dashboard';
import { buildThemeFor } from '../src/themes';
import {
  createTestContact,
  deleteTestContact,
  expect,
  stableClick,
  test,
  waitForLoading,
} from './fixtures';
// The pinned fonts/clock harness is shared with pseudoLocale.spec.ts — see its
// header for why both layout-sensitive specs need it.
import { awaitPinFonts, pinRenderingEnvironment } from './pinnedEnvironment';

// The light card fill; masks a non-deterministic avatar without a magenta box.
const AVATAR_MASK_COLOR = buildThemeFor('mycorrhizal', 'light').palette.surface.raised;

// ---------------------------------------------------------------------------
// Fixed wire responses — the views' data, decoupled from shared test-user
// state and from the random/date content the real backend would return.
// ---------------------------------------------------------------------------

const FIXED_CIRCLES: Circle[] = [
  {
    id: 'circle-friends',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'Friends',
  },
  {
    id: 'circle-work',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'Work',
  },
  {
    id: 'circle-family',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'Family',
  },
];

const FIXED_MEMBERS: CircleMember[] = [
  { id: 1, circle_id: 'circle-friends', member_vcard_uid: 'uid-alice-johnson' },
  { id: 2, circle_id: 'circle-work', member_vcard_uid: 'uid-alice-johnson' },
  { id: 3, circle_id: 'circle-family', member_vcard_uid: 'uid-bob-smith' },
];

// Slim GET /contacts list projection (ContactSummaryDTO) — five rows covering
// email/phone/birthday/org presence and a favorite, so the list renders every
// row affordance (star, chips, initials) without relying on the seeded data.
const FIXED_CONTACT_SUMMARIES: ContactSummaryDTO[] = [
  {
    id: 1,
    uid: 'uid-alice-johnson',
    firstname: 'Alice',
    lastname: 'Johnson',
    nickname: '',
    fn: 'Alice Johnson',
    primary_email: 'alice@example.com',
    primary_phone: '+1 555-0101',
    birthday: '1990-03-15',
    org: 'Acme Corp',
    photo: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: true,
  },
  {
    id: 2,
    uid: 'uid-bob-smith',
    firstname: 'Bob',
    lastname: 'Smith',
    nickname: '',
    fn: 'Bob Smith',
    primary_email: 'bob@example.com',
    primary_phone: '',
    birthday: '',
    org: '',
    photo: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: false,
  },
  {
    id: 3,
    uid: 'uid-carol-williams',
    firstname: 'Carol',
    lastname: 'Williams',
    nickname: '',
    fn: 'Carol Williams',
    primary_email: 'carol@example.com',
    primary_phone: '',
    birthday: '1985-07-22',
    org: '',
    photo: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: false,
  },
  {
    id: 4,
    uid: 'uid-david-brown',
    firstname: 'David',
    lastname: 'Brown',
    nickname: '',
    fn: 'David Brown',
    primary_email: 'david@example.com',
    primary_phone: '',
    birthday: '',
    org: 'Globex',
    photo: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: false,
  },
  {
    id: 5,
    uid: 'uid-eve-davis',
    firstname: 'Eve',
    lastname: 'Davis',
    nickname: '',
    fn: 'Eve Davis',
    primary_email: '',
    primary_phone: '+1 555-0105',
    birthday: '',
    org: '',
    photo: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: false,
  },
];

// The quick-filter pills call GET /contacts/counts separately from the list,
// so intercepting the list alone leaves three numbers reading the shared
// test-user's live rows. Other specs create and delete contacts under that
// user while this one runs, which moved "Has contact info 5" to 6 and failed
// the baseline with a 60-pixel diff (#3355 follow-up). Pin the counts to the
// fixed list above: five rows, one favorite, all five contactable.
const FIXED_CONTACT_COUNTS: ContactCounts = {
  all: FIXED_CONTACT_SUMMARIES.length,
  favorites: FIXED_CONTACT_SUMMARIES.filter((contact) => contact.is_favorite).length,
  has_contact_info: FIXED_CONTACT_SUMMARIES.length,
};

// The dashboard composite (GET /dashboard). overdue/reach_out_suggestions/
// contact_sync_conflicts stay empty so those blocks render nothing at all —
// the "all-clear dashboard stays clean" rule — while favorites/birthdays/
// reminders/random fill their columns with a representative mix.
function legacyContact(
  overrides: Partial<Contact> & Pick<Contact, 'ID' | 'firstname' | 'lastname'>,
): Contact {
  return {
    nickname: '',
    email: '',
    phone: '',
    photo_thumbnail: '',
    archived: false,
    is_favorite: false,
    ...overrides,
  };
}

const FIXED_FAVORITES: Contact[] = [
  legacyContact({
    ID: 1,
    uid: 'uid-alice-johnson',
    firstname: 'Alice',
    lastname: 'Johnson',
    email: 'alice@example.com',
    is_favorite: true,
  }),
  legacyContact({ ID: 2, uid: 'uid-bob-smith', firstname: 'Bob', lastname: 'Smith' }),
];

const FIXED_BIRTHDAYS: Birthday[] = [
  { type: 'contact', name: 'Alice Johnson', birthday: '1990-03-15', contact_id: 1 },
  { type: 'contact', name: 'Bob Smith', birthday: '1988-11-02', contact_id: 2 },
];

const FIXED_REMINDERS: DashboardReminder[] = [
  {
    ID: 11,
    message: 'Call Bob about the hiking trip',
    by_mail: true,
    remind_at: '2026-08-20T09:00:00Z',
    recurrence: 'once',
    reoccur_from_completion: true,
    completed: false,
    email_sent: false,
    contact_id: 2,
    contact_name: 'Bob Smith',
  },
  {
    ID: 12,
    message: 'Water the plants at home',
    by_mail: false,
    remind_at: '2026-08-29T18:00:00Z',
    recurrence: 'weekly',
    reoccur_from_completion: true,
    completed: false,
    email_sent: false,
    contact_id: 3,
    contact_name: 'Carol Williams',
  },
];

const FIXED_RANDOM_CONTACTS: Contact[] = [
  legacyContact({ ID: 5, uid: 'uid-eve-davis', firstname: 'Eve', lastname: 'Davis' }),
  legacyContact({ ID: 4, uid: 'uid-david-brown', firstname: 'David', lastname: 'Brown' }),
  legacyContact({ ID: 3, uid: 'uid-carol-williams', firstname: 'Carol', lastname: 'Williams' }),
];

// Typed against the wire contract so a new required field (issue #1791's
// `*_total`) cannot silently go missing from this hand-written fixture -- an
// old fixture left the dashboard rendering "Showing N of" with a blank total.
const FIXED_DASHBOARD: DashboardResponse = {
  birthdays: FIXED_BIRTHDAYS,
  random_contacts: FIXED_RANDOM_CONTACTS,
  upcoming_reminders: FIXED_REMINDERS,
  overdue: [],
  favorites: FIXED_FAVORITES,
  reach_out_suggestions: [],
  contact_sync_conflicts: [],
  data_decay_overdue: [],
  birthdays_total: FIXED_BIRTHDAYS.length,
  upcoming_reminders_total: FIXED_REMINDERS.length,
  overdue_total: 0,
  reach_out_suggestions_total: 0,
  contact_sync_conflicts_total: 0,
  data_decay_overdue_total: 0,
  contacts_total: 25,
  favorites_total: 3,
  reminders_due_week_total: 1,
};

/** Fixed circles response — drives the list's filter dropdown and row chips. */
async function interceptCircles(page: Page): Promise<void> {
  await page.route('**/api/v1/circles?*', (route) =>
    route.fulfill({
      json: {
        circles: FIXED_CIRCLES,
        total: FIXED_CIRCLES.length,
        next_cursor: '',
        limit: 200,
        members: FIXED_MEMBERS,
      },
    }),
  );
}

/** Fixed GET /contacts list response, decoupled from parallel-spec DB churn. */
async function interceptContactsList(page: Page): Promise<void> {
  await page.route('**/api/v1/contacts?*', (route) =>
    route.fulfill({
      json: { contacts: FIXED_CONTACT_SUMMARIES, next_cursor: '', limit: 10 },
    }),
  );
  // The pills' totals are a separate endpoint; pin them too so the baseline
  // does not chase contacts another parallel spec creates.
  await page.route('**/api/v1/contacts/counts*', (route) =>
    route.fulfill({ json: FIXED_CONTACT_COUNTS }),
  );
}

// ---------------------------------------------------------------------------
// Desktop (1280x720 — the chromium project's pinned device/viewport)
// ---------------------------------------------------------------------------

// Baselines are taken against the shared, settings-immutable `testuser` (issue
// #1480): the fixture fails any test here that writes an account setting.
test.use({ sharedUser: true });

// Issue #1479: the committed baselines are Chromium-on-Linux renders; Firefox
// rasterizes text/borders differently, so the nightly all-browsers run would
// fail every screenshot for a reason that is not a regression.
test.beforeEach(({ browserName }) => {
  test.skip(browserName !== 'chromium', 'screenshot baselines are Chromium-on-Linux only');
});

test.describe('Visual regression (desktop)', () => {
  test.use({ viewport: { width: 1280, height: 720 } });

  test('dashboard', async ({ page }) => {
    await pinRenderingEnvironment(page);
    await interceptCircles(page);
    await page.route(
      (url) => url.pathname === '/api/v1/dashboard',
      (route) => route.fulfill({ json: FIXED_DASHBOARD }),
    );

    await page.goto('/');
    await awaitPinFonts(page);
    await waitForLoading(page);

    await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible();
    await expect(page).toHaveScreenshot('desktop-dashboard.png', { fullPage: true });
  });

  test('contacts list', async ({ page }) => {
    await pinRenderingEnvironment(page);
    await interceptCircles(page);
    await interceptContactsList(page);

    await page.goto('/contacts');
    await awaitPinFonts(page);
    await waitForLoading(page);

    await expect(page.getByRole('heading', { name: /contacts/i })).toBeVisible();
    await expect(page.getByText('Alice Johnson')).toBeVisible();
    await expect(page).toHaveScreenshot('desktop-contacts-list.png', { fullPage: true });
  });

  test('contact detail', async ({ page }) => {
    await pinRenderingEnvironment(page);
    const contact = await createTestContact(page.request, {
      firstname: 'E2EFixtureVera',
      lastname: 'Visual',
      emails: [{ type: 'home', value: 'vera.visual@example.com' }],
      phones: [{ type: 'mobile', value: '+1 555-0199' }],
      birthday: '1988-05-20',
      circles: ['Friends'],
    });

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await awaitPinFonts(page);
      await waitForLoading(page);

      await expect(page.getByRole('heading', { name: /Vera Visual/i })).toBeVisible();
      // The fill is keyed by the server-assigned contact id, which depends on
      // what else the parallel suite has created. Mask only the avatar with the
      // card fill so this baseline pins layout, not the hash; the fixed-id
      // dashboard and contacts-list baselines still cover the palette itself.
      await expect(page).toHaveScreenshot('desktop-contact-detail.png', {
        mask: [page.getByTestId('contact-avatar')],
        maskColor: AVATAR_MASK_COLOR,
      });
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('add reminder dialog', async ({ page }) => {
    await pinRenderingEnvironment(page);
    const contact = await createTestContact(page.request, {
      firstname: 'E2EFixtureVera',
      lastname: 'Visual',
    });

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await awaitPinFonts(page);
      await waitForLoading(page);

      await stableClick(page.getByRole('button', { name: /add.*reminder/i }));
      const dialog = page.getByRole('dialog');
      await expect(dialog).toBeVisible();
      await expect(dialog).toHaveScreenshot('desktop-add-reminder-dialog.png');
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

// ---------------------------------------------------------------------------
// Phone width (390x844) — the responsive layout the a11y + T31/T45 suites
// guard functionally; these pin it visually.
// ---------------------------------------------------------------------------

test.describe('Visual regression (mobile)', () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test('dashboard', async ({ page }) => {
    await pinRenderingEnvironment(page);
    await interceptCircles(page);
    await page.route(
      (url) => url.pathname === '/api/v1/dashboard',
      (route) => route.fulfill({ json: FIXED_DASHBOARD }),
    );

    await page.goto('/');
    await awaitPinFonts(page);
    await waitForLoading(page);

    await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible();
    await expect(page).toHaveScreenshot('mobile-dashboard.png', { fullPage: true });
  });

  test('contact detail', async ({ page }) => {
    await pinRenderingEnvironment(page);
    const contact = await createTestContact(page.request, {
      firstname: 'E2EFixtureVera',
      lastname: 'Visual',
      emails: [{ type: 'home', value: 'vera.visual@example.com' }],
      phones: [{ type: 'mobile', value: '+1 555-0199' }],
      birthday: '1988-05-20',
    });

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await awaitPinFonts(page);
      await waitForLoading(page);

      await expect(page.getByRole('heading', { name: /Vera Visual/i })).toBeVisible();
      await expect(page).toHaveScreenshot('mobile-contact-detail.png', {
        mask: [page.getByTestId('contact-avatar')],
        maskColor: AVATAR_MASK_COLOR,
      });
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
