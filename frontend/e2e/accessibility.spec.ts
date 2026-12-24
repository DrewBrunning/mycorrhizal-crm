import type { Page } from '@playwright/test';
import { request as apiRequest } from '@playwright/test';
import type { SystemEventsResponse } from '../src/api/systemEvents';
import type { SystemStatusResponse } from '../src/api/systemStatus';
// Used only by the #3041 regression case below to pin a shipped regression palette.
import { THEME_TOKENS } from '../src/themes/generated/tokens';
import { SKIP_COLOR_CONTRAST } from './a11yChecks';
import {
  assertNoAaaContrastViolations,
  assertNoAxeRuleViolations,
  assertNoBlockingA11yViolations,
  assertNoRepeatedAccessibleNames,
  createTestContact,
  deleteTestContact,
  expect,
  LOGGED_OUT,
  MIN_TOUCH_TARGET_BOX_PX,
  SKIP_A11Y_SCAN,
  skipsColorContrast,
  test,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { keyboardFocusViolations, positiveTabindexViolations } from './focusOrder';
import { collectTabindexEntries, describeActiveStop, walkTabOrder } from './focusWalk';
import { API_BASE_URL } from './global-setup';
import { measureInputTextContrast } from './inputContrast';
import {
  claimsAaaBrandSurface,
  THEME_VARIANTS,
  type ThemeVariant,
  themeVariants,
  variantFor,
} from './themeMatrix';

/**
 * Automated accessibility smoke gate (issue #195). Landed on top of the WCAG
 * 2.2 audit (#148) so the *machine-catchable* half of its findings stay out:
 * axe-core scans every route in both themes for critical/serious violations,
 * and eslint-plugin-jsx-a11y catches the authoring-time class (unnamed icon
 * buttons, unlabeled form controls, ...) the same way TypeScript catches
 * types.
 *
 * Only `critical` and `serious` impact block. The audit also found `moderate`
 * findings (`region`, `page-has-heading-one`, `heading-order`, #211); tighten
 * the filter to include them once those fixes land.
 *
 * Every test below already ends with an explicit, targeted
 * `assertNoBlockingA11yViolations` call (scoped to a route, theme, or dialog
 * subtree) -- fixtures.ts's automatic per-test scan (issue #259) would just
 * re-scan the exact same final page state a second time for zero added
 * coverage, so this whole file opts out of it. The keyboard-focus block at the
 * end asserts browser behaviour axe cannot see, so it scans nothing.
 */

// ---------------------------------------------------------------------------
// Coverage inventory
// ---------------------------------------------------------------------------
// 24 authenticated routes x 2 themes + login/register (logged out) x 2 themes
// = 52 route scans. `:contactId` is resolved to a real contact at runtime via
// beforeAll (hardcoding an id like /contacts/2 is fragile: seeded-contact ids
// shift with the schema, and parallel specs churn the shared account's data).
const AUTH_ROUTES: Array<[string, string]> = [
  ['dashboard', '/'],
  ['contacts', '/contacts'],
  ['contact-detail', '/contacts/:contactId'],
  ['prep', '/contacts/:contactId/prep'],
  ['notes', '/notes'],
  ['activities', '/activities'],
  ['network', '/network'],
  ['map', '/map'],
  ['households', '/households'],
  ['entities', '/entities'],
  ['circles', '/circles'],
  ['shares', '/shares'],
  ['shared-with-me', '/shared-with-me'],
  ['shared-by-me', '/shared-by-me'],
  ['trash', '/trash'],
  ['device-auth', '/device'],
  ['audit', '/audit'],
  ['users', '/users'],
  ['settings', '/settings'],
  ['settings-account', '/settings/account'],
  ['settings-appearance', '/settings/appearance'],
  ['settings-privacy', '/settings/privacy'],
  ['settings-contacts-fields', '/settings/contacts-fields'],
  ['settings-tracking', '/settings/tracking'],
  ['settings-integrations', '/settings/integrations'],
  ['settings-administration', '/settings/administration'],
  ['settings-about', '/settings/about'],
  ['data-settings', '/settings/data'],
  ['triage', '/circle-tag-triage'],
  ['occasions', '/occasions'],
  ['search', '/search?q=Alice'],
  ['entity-detail', '/entities/:entityId'],
  // ShareTargetPage ignores ?text= (it reads only a Cache API `key`), so this covers the
  // "nothing was shared" state: the info alert and the "Back home" button.
  ['share-target', '/share?text=Alice%20Example'],
];

// Routes whose rows are a live feed of every write on the shared e2e account
// (the audit log lists each concurrent spec's create/delete events, so one
// contact name can legitimately appear in several "View contact" links). The
// repeated-name check (#2911) is for known populated states, not these feeds;
// axe still scans them.
const REPEATED_NAME_EXEMPT_ROUTES: ReadonlySet<string> = new Set(['audit']);

const LOGGED_OUT_ROUTES: Array<[string, string]> = [
  ['login', '/login'],
  ['register', '/register'],
];

// Default: the default theme in light + dark. A11Y_ALL_THEMES=1 (release
// battery) expands to every assets/themes/*.json id x mode; see themeMatrix.ts.
const THEMES: readonly string[] = THEME_VARIANTS.map((v) => v.name);
type Theme = string;

async function applyTheme(page: Page, theme: Theme | ThemeVariant): Promise<void> {
  const v = typeof theme === 'string' ? variantFor(theme) : theme;
  if (v.skipColorContrast) {
    test.info().annotations.push({ type: SKIP_COLOR_CONTRAST, description: 'low-contrast tier' });
  }
  await page.addInitScript(
    ([id, mode]) => {
      localStorage.setItem('themePreference', mode as string);
      if (id) localStorage.setItem('themeId', id);
    },
    [v.themeId ?? '', v.mode],
  );
}

// assertNoBlockingViolations here is just fixtures.ts's shared
// assertNoBlockingA11yViolations under its old local name — scanning only
// the dialog (not the page it sits over) when `context` is passed is
// implemented there now, shared with the automatic per-test scan so the two
// can never define "blocking" differently.
const assertNoBlockingViolations = assertNoBlockingA11yViolations;

async function gotoWithTheme(
  page: Page,
  route: string,
  theme: Theme | ThemeVariant,
): Promise<void> {
  await applyTheme(page, theme);
  await page.goto(route);
  await waitForLoading(page);
}

// Labels of the stops a walk found entirely covered by other content (2.4.11).
function obscuredStops(stops: Array<{ label: string; obscured: boolean }>): string[] {
  return stops.filter((stop) => stop.obscured).map((stop) => stop.label);
}

// Resolve a contact id for the /contacts/:contactId routes. The seeded
// "Alice Johnson" contact is upserted by global-setup every run and never
// deleted by other specs; fall back to creating one if it is somehow absent.
//
// Uses an explicitly authenticated API context, NOT the `request` fixture:
// when only a logged-out test is selected (e.g. `-g "login (light)"`),
// Playwright also applies that describe's `test.use({ storageState: LOGGED_OUT })`
// to the file-level beforeAll's `request` fixture, making it 401. An explicit
// context is deterministic regardless of the selection.
const AUTH_STORAGE_STATE = 'playwright/.auth/user.json';

// The scans look up the shared `testuser`'s seeded Alice (beforeAll below), so
// they authenticate as that same user rather than a per-worker one (issue #1480).
test.use({ sharedUser: true });

let contactId: number | undefined;
let contactCreated = false;
let entityId: string | undefined;
let entityCreated = false;

test.beforeAll(async () => {
  const ctx = await apiRequest.newContext({
    baseURL: 'http://localhost:7300',
    storageState: AUTH_STORAGE_STATE,
  });
  try {
    const entities = await ctx.get(`${API_BASE_URL}/entities?limit=1`);
    if (entities.ok()) {
      const body = await entities.json();
      const first = (body.entities ?? [])[0];
      if (first) entityId = String(first.id);
    }
    if (!entityId) {
      const made = await ctx.post(`${API_BASE_URL}/entities`, {
        data: { kind: 'organisation', name: `A11y Entity ${uniqueToken()}` },
      });
      expect(made.ok(), `create entity failed: ${made.status()} ${await made.text()}`).toBeTruthy();
      const body = await made.json();
      entityId = String((body.entity ?? body).id);
      entityCreated = true;
    }
    // Never let the scans load /entities/undefined (an error page can pass axe).
    expect(entityId, 'an entity id resolved for the /entities/:entityId scans').toBeDefined();
    const search = await ctx.get(`${API_BASE_URL}/contacts?search=Alice&limit=1`);
    if (search.ok()) {
      const { contacts } = await search.json();
      const alice = (contacts || []).find(
        (c: { firstname: string; lastname: string }) =>
          c.firstname === 'Alice' && c.lastname === 'Johnson',
      );
      if (alice) {
        contactId = alice.id;
        return;
      }
    }
    const created = await createTestContact(ctx, { firstname: 'Alice', lastname: 'Johnson' });
    contactId = created.ID;
    contactCreated = true;
  } finally {
    await ctx.dispose();
  }
});

test.afterAll(async () => {
  // Only delete what we created ourselves — never the seeded data.
  if (entityCreated && entityId) {
    const ctx = await apiRequest.newContext({
      baseURL: 'http://localhost:7300',
      storageState: AUTH_STORAGE_STATE,
    });
    try {
      await ctx.delete(`${API_BASE_URL}/entities/${entityId}`);
    } finally {
      await ctx.dispose();
    }
  }
  if (contactCreated && contactId) {
    const ctx = await apiRequest.newContext({
      baseURL: 'http://localhost:7300',
      storageState: AUTH_STORAGE_STATE,
    });
    try {
      await deleteTestContact(ctx, contactId);
    } finally {
      await ctx.dispose();
    }
  }
});

test.describe('accessibility route scans', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'already scans explicitly per route/theme' },
}, () => {
  test.describe('authenticated routes', () => {
    for (const theme of THEMES) {
      for (const [name, route] of AUTH_ROUTES) {
        test(`${name} (${theme}) has no critical or serious a11y violations`, async ({ page }) => {
          const resolved = route
            .replace(':contactId', String(contactId))
            .replace(':entityId', String(entityId));
          await gotoWithTheme(page, resolved, theme);
          await assertNoBlockingViolations(page);
          // #2920 review: the repeated-name check (#2911's class) ran only in
          // three hand-picked states. Every route scan runs it too; names do
          // not change with the theme, so once per route is enough.
          if (theme === THEMES[0] && !REPEATED_NAME_EXEMPT_ROUTES.has(name)) {
            await assertNoRepeatedAccessibleNames(page);
          }
        });
      }
    }
  });

  test.describe('logged-out routes', () => {
    test.use({ storageState: LOGGED_OUT });
    for (const theme of THEMES) {
      for (const [name, route] of LOGGED_OUT_ROUTES) {
        test(`${name} (${theme}) has no critical or serious a11y violations`, async ({ page }) => {
          await gotoWithTheme(page, route, theme);
          await assertNoBlockingViolations(page);
        });
      }
    }
  });
});

// ---------------------------------------------------------------------------
// #3041: the all-themes matrix runs only in the release battery, so pin one
// of the palettes where a coloured ToggleButton's selected state failed. MUI
// tints a `color="primary"` selected button with `action.selected` but keeps
// the label on primary.main; the theme standard checks primary.main against
// background.default/paper, never that composite. Inkcap dark rendered
// primary.main (#888888) on the tint (#2D2D2D) at 3.88:1.
// ---------------------------------------------------------------------------
test.describe('Notes filter toggle (#3041)', {
  annotation: {
    type: SKIP_A11Y_SCAN,
    description: 'scans the route explicitly for the selected toggle state',
  },
}, () => {
  test('selected scope toggle keeps AA contrast on a tinted dark surface', async ({ page }) => {
    expect(THEME_TOKENS.inkcap, 'inkcap is the pinned regression palette').toBeTruthy();
    await page.addInitScript(() => {
      localStorage.setItem('themePreference', 'dark');
      localStorage.setItem('themeId', 'inkcap');
    });
    await page.goto('/notes');
    await waitForLoading(page);
    await expect(page.getByRole('button', { name: 'All notes' })).toBeVisible();
    await assertNoBlockingViolations(page);
  });
});

// ---------------------------------------------------------------------------
// #3101: the low-contrast tier's color-contrast skip must stay with the test
// that scanned under it. A Playwright worker runs many tests (and spec files)
// in one module instance, so a module-level flag leaked into every later
// auto-scanned test in that worker. Serial pins the two tests to one worker,
// in order: the second runs right after a low-contrast scan.
// ---------------------------------------------------------------------------
const LOW_CONTRAST_VARIANT = themeVariants(true).find((v) => v.skipColorContrast);

test.describe
  .serial('low-contrast color-contrast skip is per test (#3101)', {
    annotation: { type: SKIP_A11Y_SCAN, description: 'scans the low-contrast route explicitly' },
  }, () => {
    test('a low-contrast scan skips color-contrast for its own test', async ({ page }) => {
      expect(LOW_CONTRAST_VARIANT, 'a low-contrast tier theme ships').toBeDefined();
      await gotoWithTheme(page, '/notes', LOW_CONTRAST_VARIANT as ThemeVariant);
      expect(skipsColorContrast(test.info().annotations)).toBe(true);
      await assertNoBlockingViolations(page);
    });

    test('the next test in the worker keeps color-contrast on', () => {
      expect(skipsColorContrast(test.info().annotations)).toBe(false);
    });
  });

// Issue #3290: the contact detail page now offers a route link back to the
// contacts list. Check it at the desktop and phone widths: visible, a 44px
// target, keyboard-focusable, no horizontal overflow, and no new axe finding.
// (The route scans above already cover this page at 1280px in both themes.)
test.describe('contact detail back link (#3290)', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'scans explicitly at each viewport' },
}, () => {
  for (const [width, height] of [
    [1280, 720],
    [375, 800],
  ] as const) {
    test(`back link is reachable and clear at ${width}px (#3290)`, async ({ page }) => {
      await page.setViewportSize({ width, height });
      await gotoWithTheme(page, `/contacts/${contactId}`, 'light');

      const back = page.getByRole('link', { name: 'All contacts', exact: true });
      await expect(back).toBeVisible();
      await expect(back).toHaveAttribute('href', '/contacts');
      await expect(page.getByRole('heading', { level: 1 })).toHaveCount(1);

      const box = await back.boundingBox();
      expect(box?.height ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);

      await back.focus();
      await expect(back).toBeFocused();

      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
        ),
      ).toBe(true);
      await assertNoBlockingViolations(page);
    });
  }
});

test.describe('accessibility dialog scans', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'already scans explicitly per dialog/theme' },
}, () => {
  // The audit's first pass only scanned page loads and missed every dialog.
  // Scan the dialog element itself (not the page behind it), in both themes —
  // color-contrast findings are theme-dependent, so a light-only pass could
  // still ship a dark-mode regression.
  for (const theme of THEMES) {
    test(`add contact dialog (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/contacts', theme);
      await page.getByRole('button', { name: /add/i }).click();
      await expect(page.getByRole('dialog')).toBeVisible();
      await assertNoBlockingViolations(page, '[role="dialog"]');
    });

    test(`import dialog (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/contacts', theme);
      await page.getByRole('button', { name: /import/i }).click();
      await expect(page.getByRole('dialog')).toBeVisible();
      await assertNoBlockingViolations(page, '[role="dialog"]');
    });

    // Issue #2661/#2674: the upload step must be keyboard-startable and every
    // "Maps To" select must carry an accessible name.
    test(`import mapping step (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/contacts', theme);
      await page.getByRole('button', { name: /import/i }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog.getByRole('button', { name: /choose file/i })).toBeVisible();
      await dialog.locator('#import-file-input').setInputFiles({
        name: 'a11y.csv',
        mimeType: 'text/csv',
        buffer: Buffer.from('First Name,Last Name,Email\nAda,Lovelace,ada@example.com\n'),
      });
      await expect(dialog.getByRole('combobox', { name: 'Map column Email to' })).toBeVisible();
      await assertNoBlockingViolations(page, '[role="dialog"]');
    });

    test(`review duplicates dialog (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/contacts', theme);
      await page.getByRole('button', { name: /review duplicates/i }).click();
      await expect(page.getByRole('dialog')).toBeVisible();
      await assertNoBlockingViolations(page, '[role="dialog"]');
    });

    test(`contact edit form (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, `/contacts/${contactId}`, theme);
      // Unlike the other dialogs, profile editing here is an inline form in
      // the contact header (no [role="dialog"]), so scan the document with
      // edit mode active — the equivalent state for the audit's blind spot.
      await page.locator('.edit-icon').first().click();
      await expect(page.getByRole('button', { name: 'Save' })).toBeVisible();
      await assertNoBlockingViolations(page);
    });
  }
});

// ---------------------------------------------------------------------------
// WCAG AAA checks (issue #964)
// ---------------------------------------------------------------------------
// The palette claims AAA (7:1) for specific documented token pairs, not for
// every string the app renders. The deterministic half of that claim is
// unit-tested in src/themeAccessibility.test.ts; these two blocks add the
// rendered-text half -- the brand AppBar surface, whose AAA claim each theme
// declares with `aaaBrandSurface`, and the global reduced-motion (2.3.3)
// behaviour. The app-wide axe gate above stays AA by
// design: secondary text on parchment is 6.35:1 (light) / 6.78:1 (dark),
// deliberately AA-only.

test.describe('WCAG AAA contrast (documented brand surface)', {
  annotation: {
    type: SKIP_A11Y_SCAN,
    description: 'scans the brand surface explicitly with the AAA rule',
  },
}, () => {
  for (const theme of THEMES.filter((name) => claimsAaaBrandSurface(variantFor(name)))) {
    test(`app bar brand surface (${theme}) has no AAA contrast violations`, async ({ page }) => {
      await gotoWithTheme(page, '/', theme);
      // The AppBar keeps the light-mode brand anchor and its contrastText in
      // both modes (buildTheme's MuiAppBar override).
      await assertNoAaaContrastViolations(page, 'header');
    });
  }
});

/**
 * Reads the computed motion styles of a freshly-injected probe element. Inline
 * values are used so the probe depends on no app class name; the theme's
 * reduced-motion override uses `!important`, which beats an author inline
 * declaration, so under the preference the probe reports the collapsed values.
 */
async function probeMotion(page: Page): Promise<{
  transitionMs: number;
  animationMs: number;
  scrollBehavior: string;
}> {
  return page.evaluate(() => {
    const el = document.createElement('div');
    el.style.transitionDuration = '250ms';
    el.style.animationDuration = '250ms';
    el.style.scrollBehavior = 'smooth';
    document.body.appendChild(el);
    const style = getComputedStyle(el);
    const toMs = (value: string) =>
      value.endsWith('ms') ? parseFloat(value) : parseFloat(value) * 1000;
    const result = {
      transitionMs: toMs(style.transitionDuration),
      animationMs: toMs(style.animationDuration),
      scrollBehavior: style.scrollBehavior,
    };
    el.remove();
    return result;
  });
}

test.describe('WCAG 2.3.3 reduced motion (AAA)', {
  annotation: {
    type: SKIP_A11Y_SCAN,
    description: 'asserts computed motion styles, not axe findings',
  },
}, () => {
  for (const theme of THEMES) {
    test(`prefers-reduced-motion collapses transitions and animations (${theme})`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/', theme);

      // Control: without the preference the probe's inline values stand.
      const normal = await probeMotion(page);
      expect(normal.transitionMs).toBeCloseTo(250, 0);
      expect(normal.animationMs).toBeCloseTo(250, 0);
      expect(normal.scrollBehavior).toBe('smooth');

      await page.emulateMedia({ reducedMotion: 'reduce' });
      expect(
        await page.evaluate(() => window.matchMedia('(prefers-reduced-motion: reduce)').matches),
      ).toBe(true);

      const reduced = await probeMotion(page);
      expect(reduced.transitionMs).toBeLessThan(1);
      expect(reduced.animationMs).toBeLessThan(1);
      expect(reduced.scrollBehavior).toBe('auto');
    });
  }
});

// ---------------------------------------------------------------------------
// Status text, scroll regions and landmarks (issues #1792, #1788)
// ---------------------------------------------------------------------------
// The route scans above never rendered a degraded/failing status, a
// relationship-health "On track"/overdue line or a horizontally scrolling table,
// which is how 1.83:1 "Degraded" text and an unreachable scroll region shipped.
// These specs render those states on purpose (real backend data where it can be
// made, route-patched where a state cannot be produced on demand), in both
// themes, and scan them with the same blocking gate.

test.describe('status text and landmarks (#1792)', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'scans each seeded state explicitly' },
}, () => {
  for (const theme of THEMES) {
    test(`system status with degraded/unhealthy/healthy chips (${theme})`, async ({ page }) => {
      // The real snapshot is "healthy", so stub one that renders every chip
      // colour: success (OK), warning (Degraded), error (Unhealthy), default
      // (Not configured).
      const snapshot: SystemStatusResponse = {
        overall: 'degraded',
        health: {
          status: 'degraded',
          database: { status: 'ok' },
          migrations: { status: 'ok' },
          integrity_check: { status: 'unhealthy', reason: 'check failed' },
          data_integrity: { status: 'ok' },
          restore_drill: { status: 'degraded', reason: 'drill is overdue' },
          background_jobs: { status: 'ok', jobs: [] },
          integrations: {
            immich: { status: 'ok' },
            webdav: { status: 'degraded', reason: 'slow' },
            oidc: { status: 'not_configured' },
          },
        },
        version: { version: '1.5.0', commit: 'abc1234', build_date: '2026-10-01T00:00:00Z' },
        uptime: { started_at: '2026-10-01T00:00:00Z', uptime_seconds: 3600 },
        migration: { applied: 70, latest: 70, pending: 0, dirty: false },
        config: {
          validation: [],
          features: {
            carddav: true,
            caldav: false,
            oidc: false,
            email: false,
            metrics: false,
            db_integrity_check: true,
            db_restore_drill: true,
          },
        },
        database: { sqlite_version: '3.46.0', journal_mode: 'wal', wal_bytes: 0 },
        storage: {
          database_bytes: 1024,
          filesystem: { free_bytes: 1_000_000, total_bytes: 2_000_000 },
          directories: [],
          threshold: 'ok',
        },
        update: { enabled: false },
      };
      await page.route('**/api/v1/admin/system-status', (route) =>
        route.fulfill({ json: snapshot }),
      );
      // Not gotoWithTheme: waitForLoading's height-stability poll never settles
      // on this page under the Playwright harness (page.evaluate stalls), and the
      // existing systemEvents.spec.ts likewise skips it for /system-status.
      await applyTheme(page, theme);
      await page.goto('/system-status');
      await expect(page.getByText('Overall status')).toBeVisible();
      await expect(page.getByText('Degraded').first()).toBeVisible();
      await assertNoBlockingViolations(page);
    });

    test(`system events with warn/error/failure chips (${theme})`, async ({ page }) => {
      const base = {
        created_at: '2026-10-01T10:00:00Z',
        occurred_at: '2026-10-01T10:00:00Z',
        component: 'scheduler',
        correlation_id: 'corr-1',
      };
      const events = {
        total: 3,
        system_events: [
          { ...base, id: 3, event_type: 'job_completed', severity: 'info', result: 'success' },
          { ...base, id: 2, event_type: 'job_failed', severity: 'warn', result: 'skipped' },
          {
            ...base,
            id: 1,
            event_type: 'job_failed',
            severity: 'error',
            result: 'failure',
            error: 'boom',
          },
        ],
      } satisfies SystemEventsResponse;
      await page.route('**/api/v1/admin/system-events?*', (route) =>
        route.fulfill({ json: events }),
      );
      await gotoWithTheme(page, '/system-events', theme);
      await expect(page.getByRole('table')).toBeVisible();
      await assertNoBlockingViolations(page);
    });

    test(`relationship health "On track" and overdue text (${theme})`, async ({
      page,
      request,
    }) => {
      // Four themed page loads plus full axe scans: ~29s on the four-worker
      // Firefox nightly, which left no margin inside the 30s default (#3766).
      test.setTimeout(60_000);
      // Unique names: this test runs once per theme and its contacts are
      // soft-deleted into the Trash, where same-named rows from earlier runs
      // tripped the Trash route scan's repeated-accessible-name check.
      const token = uniqueToken();
      const onTrack = await createTestContact(request, { firstname: `A11yOnTrack${token}` });
      const overdue = await createTestContact(request, { firstname: `A11yOverdue${token}` });
      try {
        const daysAgo = (n: number) => new Date(Date.now() - n * 86_400_000).toISOString();
        for (const [contact, date] of [
          [onTrack, daysAgo(1)],
          [overdue, daysAgo(90)],
        ] as const) {
          const activity = await request.post(`${API_BASE_URL}/activities`, {
            data: { title: 'Coffee', type: 'visit', date, contact_ids: [contact.ID] },
          });
          expect(activity.ok(), `activity: ${await activity.text()}`).toBeTruthy();
          const cadence = await request.post(`${API_BASE_URL}/cadence-policies`, {
            data: { entity_id: contact.uid, target_interval_days: 30 },
          });
          expect(cadence.ok(), `cadence: ${await cadence.text()}`).toBeTruthy();
        }

        for (const route of [`/contacts/${onTrack.ID}`, `/contacts/${onTrack.ID}/prep`]) {
          await gotoWithTheme(page, route, theme);
          await expect(page.getByText('On track').first()).toBeVisible({ timeout: 15000 });
          await assertNoBlockingViolations(page);
        }
        for (const route of [`/contacts/${overdue.ID}`, `/contacts/${overdue.ID}/prep`]) {
          await gotoWithTheme(page, route, theme);
          await expect(page.getByText(/days overdue/).first()).toBeVisible({ timeout: 15000 });
          await assertNoBlockingViolations(page);
        }
      } finally {
        await deleteTestContact(request, onTrack.ID);
        await deleteTestContact(request, overdue.ID);
      }
    });

    // axe's `region` rule is `moderate`/best-practice, so the app-wide gate
    // (critical/serious) never saw the sidebar logo sitting outside every
    // landmark. Default viewport is 1280px, where the permanent drawer renders.
    test(`every piece of content is inside a landmark (${theme})`, async ({ page }) => {
      for (const route of ['/', '/contacts', '/audit', '/settings']) {
        await gotoWithTheme(page, route, theme);
        await assertNoAxeRuleViolations(page, ['region']);
      }
    });
  }
});

test.describe('audit log at narrow widths (#1788, #1792)', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'scans explicitly at each viewport' },
}, () => {
  test('the scrolling table region is focusable and labelled', async ({ page }) => {
    // 920px wide: the permanent drawer takes 256px, leaving less than the
    // table's 640px minimum, so the container genuinely scrolls horizontally.
    await page.setViewportSize({ width: 920, height: 900 });
    await gotoWithTheme(page, '/audit', 'light');
    const region = page.getByRole('region', { name: 'Audit log' });
    await expect(region).toBeVisible();
    await expect.poll(() => region.evaluate((el) => el.scrollWidth > el.clientWidth)).toBe(true);
    await region.focus();
    await expect(region).toBeFocused();
    await assertNoAxeRuleViolations(page, ['scrollable-region-focusable']);

    // The table is wider than its container; a keyboard user must be able to
    // scroll it without a pointer. ArrowRight scrolls the focused region.
    await page.keyboard.press('ArrowRight');
    await expect.poll(() => region.evaluate((el) => el.scrollLeft)).toBeGreaterThan(0);
  });

  for (const width of [320, 390]) {
    test(`phones (${width}px) get a readable card list with no sideways scroll`, async ({
      page,
    }) => {
      await page.setViewportSize({ width, height: 800 });
      await gotoWithTheme(page, '/audit', 'light');
      const list = page.getByRole('list', { name: 'Audit log' });
      await expect(list).toBeVisible();
      await expect(page.getByRole('table')).toHaveCount(0);
      // Every card shows its entity and operation chips -- not 2 of 5 columns.
      await expect(list.getByRole('listitem').first().locator('.MuiChip-root')).toHaveCount(2);
      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
        ),
      ).toBe(true);
      await assertNoBlockingViolations(page);
    });
  }
});

// #2695: the open top-bar search dropdown had invalid listbox/group ARIA
// (aria-required-children / aria-required-parent) and an unnamed input.
test.describe('global search dropdown (#2695)', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'scans the open dropdown explicitly' },
}, () => {
  for (const theme of THEMES) {
    test(`open dropdown (${theme}) has no critical or serious a11y violations`, async ({
      page,
    }) => {
      await gotoWithTheme(page, '/', theme);
      const box = page.getByRole('combobox', { name: 'Search everything' });
      await box.fill('Alice');
      await expect(page.getByRole('listbox')).toBeVisible();

      // #3097: axe reports this input as `incomplete`, so measure the typed
      // text against the surface it sits on. #3048 pins the field in the
      // sidebar at >= md (this spec's default viewport), so that surface is
      // the drawer's paper, not the AppBar; scanning the page keeps the check
      // with the field instead of hard-coding one shell region.
      const variant = variantFor(theme);
      // The tier's `text.primary` floor from scripts/themes/grounds.mjs.
      const floor = variant.tier === 'high-contrast' ? 10 : variant.skipColorContrast ? 3 : 7;
      const typed = (await measureInputTextContrast(page)).find(
        (e) => e.selector === 'input[aria-label="Search everything"]' && e.kind === 'value',
      );
      expect(typed, 'search field typed text was not measured').toBeDefined();
      expect(
        typed?.ratio,
        `${theme}: typed search text on its surface is ${typed?.ratio}:1, needs ${floor}:1`,
      ).toBeGreaterThanOrEqual(floor);

      await assertNoBlockingViolations(page);
      await assertNoAxeRuleViolations(page, [
        'aria-required-children',
        'aria-required-parent',
        'list',
        'aria-input-field-name',
      ]);
    });
  }
});

// ---------------------------------------------------------------------------
// Keyboard focus
// ---------------------------------------------------------------------------
// axe reads the static DOM, so none of the defects below can appear in its
// report: a keyboard trap, a focus point lost between controls, a positive
// tabindex that overrides document order, and a control that takes keyboard
// focus without a `:focus-visible` indicator. These specs press Tab through the
// real app shell and assert the invariants in focusOrder.ts (unit-tested in
// focusOrder.vitest.ts). Browser/theme-independent, so light only -- the
// tab order is not a colour decision.
test.describe('keyboard focus', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'presses Tab; the page state is unchanged' },
}, () => {
  // Deliberately not every route: each walk is one Tab press plus one DOM probe
  // per stop, and a table-heavy page (contacts, audit) has hundreds. These two
  // cover the three regions the app shell composes -- skip link, app bar,
  // drawer navigation and the main landmark -- plus a form-heavy page.
  const KEYBOARD_ROUTES: Array<[string, string]> = [
    ['dashboard', '/'],
    ['settings', '/settings'],
  ];

  // /settings carries the integrations list (each row has move/edit/delete), so
  // its tab order is long; the cap only bounds a genuine trap.
  const MAX_TAB_STEPS = 400;

  test('the skip link is the first tab stop and moves focus into main', async ({ page }) => {
    await gotoWithTheme(page, '/', 'light');

    await page.keyboard.press('Tab');
    const skipLink = page.locator('a[href="#main-content"]');
    await expect(skipLink).toBeFocused();
    // The link is off-screen until focused (left: -9999px -> 0), so a focused
    // link must be on screen: keyboard users have to see where they are.
    const box = await skipLink.boundingBox();
    expect(box, 'the focused skip link must have a box').not.toBeNull();
    expect(box?.x ?? -1).toBeGreaterThanOrEqual(0);
    await expect(skipLink).toHaveText(/\S/);

    await page.keyboard.press('Enter');
    await expect
      .poll(() =>
        page.evaluate(() => {
          const main = document.getElementById('main-content');
          return (
            !!main && (document.activeElement === main || main.contains(document.activeElement))
          );
        }),
      )
      .toBe(true);
  });

  for (const [name, route] of KEYBOARD_ROUTES) {
    test(`${name}: Tab reaches every control, in document order, with no trap`, async ({
      page,
    }) => {
      await gotoWithTheme(page, route, 'light');
      const walk = await walkTabOrder(page, MAX_TAB_STEPS);

      const violations = keyboardFocusViolations(walk);
      // The stop labels make a failure diagnosable without a trace download;
      // the tail is elided because /settings has hundreds of stops.
      const shown = walk.stops.map((s) => s.label);
      const tabStops = [
        ...shown.slice(0, 60),
        ...(shown.length > 60 ? [`…${shown.length - 60} more`] : []),
      ];
      expect(violations, `tab stops:\n${tabStops.join('\n')}`).toEqual([]);
    });

    test(`${name}: no control overrides the tab order with a positive tabindex`, async ({
      page,
    }) => {
      await gotoWithTheme(page, route, 'light');
      expect(positiveTabindexViolations(await collectTabindexEntries(page))).toEqual([]);
    });
  }

  // WCAG 2.2 SC 2.4.11 Focus Not Obscured (#3210, #3211): the fixed app bar and
  // the sticky /contacts filter block must never leave a focused control
  // entirely behind them. Shift+Tab is where the app bar bites (focus moves to a
  // control already inside the viewport, so the browser does not scroll it
  // clear), and 320x256 is a 400% zoom of a 1280x1024 window. Reduced motion is
  // on so the scroll settles before the probe instead of animating under it.
  const OBSCURED_VIEWPORTS = [
    { width: 1280, height: 720 },
    { width: 375, height: 800 },
    { width: 320, height: 256 },
  ];
  const OBSCURED_ROUTES: Array<[string, string, RegExp]> = [
    ['dashboard', '/', /dashboard/i],
    ['settings', '/settings', /^settings$/i],
    ['activities', '/activities', /^activities$/i],
    ['occasions', '/occasions', /^occasions$/i],
  ];

  for (const viewport of OBSCURED_VIEWPORTS) {
    for (const [name, route, readyHeading] of OBSCURED_ROUTES) {
      for (const direction of ['forward', 'backward'] as const) {
        test(`${name} at ${viewport.width}x${viewport.height}: no focused control is hidden under the app bar (${direction})`, async ({
          page,
        }) => {
          await page.setViewportSize(viewport);
          await page.emulateMedia({ reducedMotion: 'reduce' });
          await gotoWithTheme(page, route, 'light');
          // Per-route readiness (issue #3468): the focus walk must not start
          // while the route is still hydrating its heading/list, or a
          // momentarily-covered control looks like a WCAG 2.4.11 failure.
          await page.waitForLoadState('networkidle');
          await expect(page.getByRole('heading', { level: 1, name: readyHeading })).toBeVisible();
          const walk = await walkTabOrder(page, MAX_TAB_STEPS, { direction });
          // An incomplete walk proves only the stops it happened to visit; a
          // budget-exhausted sweep must not pass vacuously (#3703).
          expect(walk.completed, `${name} ${direction}`).toBe(true);
          expect(obscuredStops(walk.stops)).toEqual([]);
        });
      }
    }
  }

  for (const viewport of OBSCURED_VIEWPORTS) {
    test(`contacts at ${viewport.width}x${viewport.height}: no focused control is hidden under the app bar or the filter block`, async ({
      page,
    }) => {
      await page.setViewportSize(viewport);
      await page.emulateMedia({ reducedMotion: 'reduce' });
      await gotoWithTheme(page, '/contacts', 'light');
      // A real list: at least one row plus the pagination controls below it.
      await expect(page.getByText('Alice Johnson').first()).toBeVisible();
      await expect(page.getByRole('combobox', { name: /per page/i })).toBeAttached();
      for (const direction of ['forward', 'backward'] as const) {
        const walk = await walkTabOrder(page, MAX_TAB_STEPS, { direction });
        // An incomplete walk proves only the stops it happened to visit; a
        // budget-exhausted sweep must not pass vacuously. The backward walk on
        // /contacts used to never detect its wrap and ran all 400 steps, which
        // is what timed this test out on a slow runner (#3703).
        expect(walk.completed, direction).toBe(true);
        expect(obscuredStops(walk.stops), direction).toEqual([]);
      }
    });
  }

  test('contacts: the filter block stays sticky at 1280x720 and 375x800', async ({ page }) => {
    for (const viewport of [
      { width: 1280, height: 720 },
      { width: 375, height: 800 },
    ]) {
      await page.setViewportSize(viewport);
      await gotoWithTheme(page, '/contacts', 'light');
      const search = page.getByLabel('Search contacts…');
      const position = await search.evaluate((el) => {
        for (let node: HTMLElement | null = el; node; node = node.parentElement) {
          const value = getComputedStyle(node).position;
          if (value === 'sticky') return value;
        }
        return 'not-sticky';
      });
      expect(position, `${viewport.width}x${viewport.height}`).toBe('sticky');
    }
  });

  test('the add-contact dialog traps Tab and returns focus to its trigger on Escape', async ({
    page,
  }) => {
    await gotoWithTheme(page, '/contacts', 'light');
    const trigger = page.getByRole('button', { name: /add/i });
    await trigger.click();

    const dialog = page.getByRole('dialog');
    await expect(dialog).toBeVisible();
    // MUI moves focus into the dialog on open; a dialog that leaves focus on
    // the page behind it is a trap in reverse (Tab walks the hidden page).
    await expect.poll(async () => (await describeActiveStop(page)).inDialog).toBe(true);

    for (let press = 1; press <= 12; press++) {
      await page.keyboard.press('Tab');
      const stop = await describeActiveStop(page);
      expect(stop.inDialog, `Tab press ${press} left the dialog at ${stop.label}`).toBe(true);
    }

    await page.keyboard.press('Escape');
    await expect(dialog).toBeHidden();
    // Restoring focus is what lets a keyboard user carry on from where they
    // opened the dialog; losing it drops them at the top of the document.
    await expect(trigger).toBeFocused();
  });
});
