import * as crypto from 'node:crypto';
import * as path from 'node:path';
import AxeBuilder from '@axe-core/playwright';
import {
  type APIRequestContext,
  type BrowserContextOptions,
  test as base,
  expect,
  type Locator,
  type Page,
} from '@playwright/test';
import { toContactRecordInput } from '../src/api/contacts';
import {
  type A11yNode,
  describedByDistinguishes,
  EXTRA_A11Y_RULES,
  findRepeatedAccessibleNames,
  isBlockingA11yViolation,
  isExemptA11yViolationNode,
  skipsColorContrast,
  WCAG_A11Y_TAGS,
} from './a11yChecks';
import { allCandidatesAreToast, toastRetryCandidates } from './a11yRetry';
import { API_BASE_URL, E2E_CONTACT_PREFIX, TEST_USER } from './global-setup';
import {
  INPUT_TEXT_MIN_RATIO,
  inputContrastFailures,
  measureInputTextContrast,
} from './inputContrast';
import {
  deleteAccountAsAdmin,
  isSettingsMutation,
  provisionWorkerUser,
  SHARED_STORAGE_STATE,
  type WorkerUser,
} from './workerUser';

export { expect } from '@playwright/test';

export const LOGGED_OUT = { cookies: [], origins: [] };

// ---------------------------------------------------------------------------
// Automatic accessibility gate (issue #259). accessibility.spec.ts (#195)
// scans a curated inventory of routes/themes/dialogs on its own schedule;
// this closes the gap *between* audits by scanning whatever page every other
// spec happens to be left on after each test, so a new critical/serious
// violation is caught the day the feature that introduced it lands, not at
// the next dedicated audit sweep.
//
// Implemented by overriding the built-in `page` fixture (the documented
// Playwright pattern for wrapping a fixture) rather than a separate
// `auto: true` fixture that itself depends on `page` -- that would force
// Playwright to spin up a browser page for every test in the file,
// including the many API-only specs that destructure `{ request }` and
// never touch `page` at all (contactSort.spec.ts, search.spec.ts,
// timelineEndpoint.spec.ts, ...). Overriding `page` instead means this
// teardown only ever runs for tests that actually requested a page.
// ---------------------------------------------------------------------------

// Blocking impact levels, the WCAG tag set, and the extra any-impact rules
// live in a11yChecks.ts so vitest can pin them and the automatic per-test scan
// and accessibility.spec.ts cannot drift.
export { EXTRA_A11Y_RULES, WCAG_A11Y_TAGS };

/**
 * axe's WCAG 1.4.6 Contrast (Enhanced) rule, the AAA (7:1) sibling of
 * `color-contrast`. It is disabled by default (AAA is not part of the app-wide
 * gate), so it must be opted into per call. Scoped deliberately: this palette
 * claims AAA only for the documented token pairs -- secondary text on the
 * parchment card surface is AA-only by design (6.35:1 light / 6.78:1 dark), so
 * running this rule over a whole route reports hundreds of AA-not-AAA pairs
 * that are not regressions. It is used against the brand-surface subtree, whose
 * pair *is* claimed AAA (issue #964).
 */
export const AAA_CONTRAST_RULE = 'color-contrast-enhanced';

/**
 * Annotation `type` a spec uses to opt a `test`/`test.describe` block out of
 * the automatic per-test scan below, for flows that intentionally render a
 * transient state (mid-animation toast, a deliberately-broken form left
 * showing a validation error, ...) where scanning whatever the page happens
 * to be doing right as the test body returns would be a false positive.
 * Scope the annotation to the smallest block that actually needs it rather
 * than disabling a whole file.
 *
 * Usage:
 *   test.describe('flow with a transient state', {
 *     annotation: { type: SKIP_A11Y_SCAN, description: 'why' },
 *   }, () => { ... });
 */
export const SKIP_A11Y_SCAN = 'skip-a11y-scan';

/**
 * Annotation type that opts a test out of the automatic uncaught-page-error
 * check (see `context` below). Use it only for a test that provokes a page
 * error on purpose, with the reason as the annotation description:
 *   test.info().annotations.push({ type: ALLOW_PAGE_ERRORS, description: '…' })
 */
export const ALLOW_PAGE_ERRORS = 'allow-page-errors';

/**
 * Waits for any in-flight CSS transition/animation on `context` (default: the
 * whole page) to settle before a contrast-sensitive scan runs.
 *
 * Root-caused a real nightly flake (issue #1279, run 36406818436): the
 * "import dialog (light)" dialog scan only waits for
 * `page.getByRole('dialog')` to become visible, which Playwright considers
 * true as soon as the dialog is attached and non-zero-size -- not once MUI's
 * ~225ms Fade/Grow open transition finishes. Neither this repo's dev server
 * nor a manual axe-core run against the settled DOM reproduces any
 * color-contrast violation on that dialog's helper text (it measures 6.35:1,
 * comfortably over the 4.5:1 floor, matching the AA claim documented on
 * `text.secondary` in theme.ts) -- but the CI failure's own violation payload
 * reported both the foreground and background shifted several points toward
 * each other from their steady-state hex values, consistent with axe
 * sampling a still-fading-in frame rather than the resting one. None of the
 * dialog-scan tests set `prefers-reduced-motion: reduce` (only one dedicated
 * test in accessibility.spec.ts does), so the transition is genuinely
 * running when `assertNoBlockingA11yViolations` is called right after
 * `toBeVisible()`.
 *
 * `Element.getAnimations()` (Web Animations API) returns running CSS
 * transitions as well as CSS/WAAPI animations, so this covers MUI's
 * transition-based Dialog/Fade/Grow without needing to special-case them.
 *
 * Two guards keep this from hanging the scan (the bug that turned the above
 * fix into a red `Run E2E Tests` on PR #1281, job 109021190856):
 *
 * 1. Skip animations that can never settle. MUI's indeterminate
 *    `CircularProgress`/`LinearProgress`/`Skeleton` -- and a keyboard-focus
 *    ripple's `pulsate` (`TouchRipple.js`, `animation-iteration-count:
 *    infinite`) -- never fire `finished`, so awaiting one hangs forever. The
 *    failing case was `reminders.spec.ts`'s "should show reminder form
 *    fields": `Escape` closes the dialog and MUI restores focus to the
 *    trigger button; the Escape keydown had set MUI's global keyboard-modality
 *    flag, so the restored focus counted as focus-visible and started an
 *    infinite pulsate ripple. `getComputedTiming().iterations` is `Infinity`
 *    for exactly those; only finite animations can be waited out.
 * 2. Cap the wait anyway, matching the per-test wait below. A finite
 *    animation can still be interrupted or thrash, and the whole point of
 *    this helper is to settle *before* a scan, not to block it.
 *
 * Issue #1437 (the dark-mode replay of #1279) fixed two further gaps in the
 * original scope-based wait:
 *
 * 3. It scanned only the `context` subtree, but MUI applies the Dialog
 *    Fade/Grow to the *container* wrapping the `[role="dialog"]` paper -- an
 *    ancestor of that subtree -- so `root.getAnimations({ subtree: true })`
 *    never saw the open transition at all. Scan the whole document instead
 *    (the per-test scan below always did); the finite-only filter and the cap
 *    keep it bounded.
 * 4. It queried once, immediately after `toBeVisible()` -- which Playwright
 *    reports as soon as the paper is attached, before the Fade has started a
 *    frame later. Let two animation frames pass, then wait again, so a
 *    transition that begins in that window is still caught.
 */
async function waitForAnimationsToSettle(page: Page): Promise<void> {
  await page.evaluate(() => {
    const finiteAnimations = () =>
      document
        .getAnimations()
        .filter((a) => a.effect?.getComputedTiming().iterations !== Infinity)
        .map((a) => a.finished.catch(() => {}));

    const settle = () =>
      Promise.race([
        Promise.all(finiteAnimations()),
        new Promise((resolve) => setTimeout(resolve, 500)),
      ]);

    const nextFrame = () =>
      new Promise<void>((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(() => resolve())),
      );

    return settle().then(nextFrame).then(settle);
  });
}

/**
 * True when the blocking violations match the signature of a toast caught
 * mid-exit (see assertNoBlockingA11yViolations); the rule lives in a11yRetry.ts
 * so it is unit-tested.
 */
async function onlyTransientToastContrast(
  page: Page,
  violations: Awaited<ReturnType<AxeBuilder['analyze']>>['violations'],
): Promise<boolean> {
  const candidates = toastRetryCandidates(violations);
  if (candidates === null) return false;
  return page.evaluate(allCandidatesAreToast, candidates).catch(() => false);
}

/**
 * Runs axe-core against `page` (or, scoped via `context` -- a CSS selector,
 * typically `[role="dialog"]` -- against just that subtree) and fails on any
 * `critical`/`serious` violation. Shared by the automatic per-test check
 * below and accessibility.spec.ts's own dedicated route/theme/dialog scans,
 * so the two can never drift out of sync on what counts as blocking.
 */
// #3041/#3101: the low-contrast theme tier knowingly fails WCAG AA, so axe's
// `color-contrast` is skipped while a scan runs under it (and only then). The
// opt-out is a per-test annotation (see a11yChecks.skipsColorContrast), never
// worker-level state, so it cannot leak into a later test.
export { skipsColorContrast };

export async function assertNoBlockingA11yViolations(
  page: Page,
  context?: string,
  exclude: string[] = [],
): Promise<void> {
  await waitForAnimationsToSettle(page);
  // axe's runOnly takes one selector type. Tag selection cannot be combined
  // with withRules(), so pass the tag set as runOnly and opt the extra rules
  // back in through `rules` (rule-level `enabled` is consulted before the tag
  // filter -- see axe-core's ruleShouldRun).
  const extraRules: Record<string, { enabled: boolean }> = Object.fromEntries(
    EXTRA_A11Y_RULES.map((id) => [id, { enabled: true }]),
  );
  const skipContrast = skipsColorContrast(test.info().annotations);
  if (skipContrast) extraRules['color-contrast'] = { enabled: false };
  const scan = async () => {
    const builder = new AxeBuilder({ page }).options({
      runOnly: { type: 'tag', values: WCAG_A11Y_TAGS },
      rules: extraRules,
    });
    if (context) {
      builder.include(context);
    }
    for (const selector of exclude) {
      // Regions produced by another worker's fixtures (issue #3468): the
      // automatic teardown scan runs while sibling workers add/remove their
      // own accounts, and scanning their transient rows attributed an
      // unrelated a11y failure to this test. Callers pass selectors they
      // marked; explicit route/dialog scans still cover their own surfaces.
      builder.exclude(selector);
    }
    const results = await builder.analyze();
    return results.violations
      .map((violation) => ({
        ...violation,
        nodes: violation.nodes.filter(
          (node) => !isExemptA11yViolationNode(violation.id, node.html),
        ),
      }))
      .filter((violation) => violation.nodes.length > 0)
      .filter(isBlockingA11yViolation);
  };
  let blocking = await scan();
  // Nightly #2086: the success toast's 4s autoHideDuration (SnackbarContext
  // showSuccess) can fire *during* the scan -- after waitForAnimationsToSettle
  // saw nothing running, because the exit transition had not started yet -- so
  // axe samples the Alert at partial opacity (fg #d9e8e0 on #35855c, 3.55:1;
  // the settled filled-success pair is fine). Rescan once, but only when every
  // violation is a color-contrast failure on a toast node (still inside a
  // Snackbar, or gone with axe's recorded html showing MuiAlert/MuiSnackbar;
  // see a11yRetry.ts), so a toast that genuinely fails contrast still fails on
  // the second scan and nothing else gets a free retry.
  if (blocking.length > 0 && (await onlyTransientToastContrast(page, blocking))) {
    await waitForAnimationsToSettle(page);
    blocking = await scan();
  }
  const detail = blocking.map((v) => ({
    id: v.id,
    impact: v.impact,
    nodes: v.nodes.length,
    firstTarget: v.nodes[0]?.target,
  }));
  expect(blocking, JSON.stringify(detail, null, 2)).toEqual([]);

  // #3102: axe returns form inputs as `incomplete` for color-contrast and never
  // checks placeholders, so the filter above cannot see a typed value or a
  // placeholder below AA. Measure the rendered colours directly. Skipped with
  // axe's own color-contrast (the low-contrast tier knowingly fails AA).
  if (!skipContrast) {
    const lowInputs = inputContrastFailures(await measureInputTextContrast(page, context));
    expect(
      lowInputs,
      `input text below ${INPUT_TEXT_MIN_RATIO}:1 (WCAG 1.4.3; axe reports inputs as incomplete)\n` +
        JSON.stringify(lowInputs, null, 2),
    ).toEqual([]);
  }
}

/**
 * Waits for a live-region announcement. `status` is the polite region used by
 * SnackbarContext for saves/deletes; `alert` is the assertive one used for
 * errors. This asserts the semantics, not just the visible text a screenshot
 * could show.
 */
export async function expectLiveAnnouncement(
  page: Page,
  role: 'status' | 'alert',
  text: string | RegExp,
): Promise<void> {
  await expect(page.getByRole(role).filter({ hasText: text }).first()).toBeVisible();
}

/**
 * Fails when two or more `button`/`link` controls inside one dialog, `main`,
 * list or grid share an accessible name (issue #2911). axe has no rule for
 * this class, and the repeated names ("Merge", "Not a duplicate", four "Add"
 * buttons) are distinct actions a screen-reader user cannot tell apart.
 *
 * Deliberately NOT part of the automatic per-test scan: on a populated account
 * legitimate user data repeats an action name (two activities both titled
 * "Coffee", two soft-deleted contacts with the same name), so running it over
 * every page would be flaky rather than wrong. Specs that build a known
 * populated state call it explicitly (accessibleNames.spec.ts and the browser
 * smoke specs); the broad axe gate above only adds the rules that are safe to
 * run everywhere.
 *
 * The walk reads Playwright's accessibility snapshot (ariaSnapshotJSON), so
 * names are the browser's computed accessible names, not raw text. Controls
 * inside a nested scope belong to that scope, not its parent. A repeated name
 * is exempt when every occurrence has its own non-empty `aria-describedby`
 * text, or when the name is in the narrow committed allowlist (a row-scoped
 * "Remove"); see a11yChecks.ts.
 *
 * Pass `context` (a CSS selector, e.g. `[role="dialog"]`) to limit the check to
 * that subtree.
 */
export async function assertNoRepeatedAccessibleNames(page: Page, context?: string): Promise<void> {
  await waitForAnimationsToSettle(page);
  const roots = context ? await page.locator(context).all() : [page.locator('body')];
  const findings: Array<{ scope: string; name: string; count: number; reason: string }> = [];

  for (const root of roots) {
    if ((await root.count()) === 0) continue;
    let snapshot: A11yNode[];
    try {
      snapshot = (await root.ariaSnapshotJSON()) as unknown as A11yNode[];
    } catch {
      // A page torn down mid-test is not a repeated-name finding; the existing
      // axe path already reports that failure.
      continue;
    }
    for (const finding of findRepeatedAccessibleNames(snapshot)) {
      if (await everyDuplicateHasItsOwnDescription(root, finding.name)) continue;
      findings.push({
        ...finding,
        reason:
          'two or more controls share this accessible name; name each action, or add aria-describedby',
      });
    }
  }

  expect(findings, JSON.stringify(findings, null, 2)).toEqual([]);
}

/**
 * The documented escape hatch: every same-named button/link carries a
 * different, non-empty `aria-describedby` target text. Resolves the attribute
 * through the real DOM so a broken id reference does not count.
 */
async function everyDuplicateHasItsOwnDescription(root: Locator, name: string): Promise<boolean> {
  // Scoped to the checked subtree: a same-named, differently described control
  // elsewhere on the page must not excuse the duplicates under this root.
  for (const role of ['button', 'link'] as const) {
    const matches = await root.getByRole(role, { name, exact: true }).all();
    if (matches.length < 2) continue;
    const descriptions = await Promise.all(
      matches.map((match) =>
        match.evaluate((node) => {
          const ids = (node.getAttribute('aria-describedby') ?? '').split(/\s+/).filter(Boolean);
          if (ids.length === 0) return null;
          const text = ids
            .map((id) => document.getElementById(id)?.textContent ?? '')
            .join(' ')
            .replace(/\s+/g, ' ')
            .trim();
          return text || null;
        }),
      ),
    );
    if (describedByDistinguishes(descriptions)) return true;
  }
  return false;
}

/**
 * Runs axe's AAA contrast rule (`color-contrast-enhanced`, SC 1.4.6) against a
 * *scoped* subtree and fails on any violation. The scope is the whole point:
 * this palette's AAA claim is a token-pair claim (see AAA_CONTRAST_RULE), and
 * only the documented pair's rendered surface is scanned here. The app-wide
 * AA gate stays `assertNoBlockingA11yViolations`.
 */
export async function assertNoAaaContrastViolations(page: Page, context: string): Promise<void> {
  await waitForAnimationsToSettle(page);
  const results = await new AxeBuilder({ page })
    .withRules([AAA_CONTRAST_RULE])
    .include(context)
    .analyze();
  const detail = results.violations.flatMap((v) =>
    v.nodes.map((n) => ({ id: v.id, target: n.target, summary: n.failureSummary })),
  );
  expect(detail, JSON.stringify(detail, null, 2)).toEqual([]);
}

/**
 * Runs specific axe rules (by id, regardless of tag or impact) and fails on any
 * violation. For rules the app-wide gate deliberately does not cover because
 * they are `moderate`/best-practice (`region`, issue #1792) or because the
 * scenario needs a specific viewport (`scrollable-region-focusable`).
 */
export async function assertNoAxeRuleViolations(
  page: Page,
  rules: string[],
  context?: string,
): Promise<void> {
  await waitForAnimationsToSettle(page);
  const builder = new AxeBuilder({ page }).withRules(rules);
  if (context) {
    builder.include(context);
  }
  const results = await builder.analyze();
  const detail = results.violations.flatMap((v) =>
    v.nodes.map((n) => ({ id: v.id, target: n.target, summary: n.failureSummary })),
  );
  expect(detail, JSON.stringify(detail, null, 2)).toEqual([]);
}

type StorageStateOption = BrowserContextOptions['storageState'];

/**
 * The per-worker-auth layer (issue #1480) with NO automatic a11y scan. Specs
 * that predate the scan and import `test` from here keep exactly the behavior
 * they had when they took Playwright's bare `test`; `test` below adds the scan.
 */
export const authTest = base.extend<
  {
    sharedUser: boolean;
    storageState: StorageStateOption;
    guardViolations: string[];
  },
  { workerUser: WorkerUser }
>({
  // Issue #1480: each worker authenticates as its OWN account (registered and
  // seeded through the API on first use, hard-deleted on teardown), so
  // account-level settings a test mutates never reach another worker and no
  // cross-process lock is needed. Specs read the credentials from here when
  // they must type them (sessionExpiry's in-place re-auth).
  workerUser: [
    async ({ browser }, use, workerInfo) => {
      const stateDir = path.join(workerInfo.project.outputDir, '.auth');
      const user = await provisionWorkerUser(browser, workerInfo.workerIndex, stateDir);
      await use(user);
      await deleteAccountAsAdmin(user.username);
    },
    { scope: 'worker', timeout: 60_000 },
  ],

  // Opt a file/describe into the shared, settings-immutable `testuser` (the
  // auto-admin) with `test.use({ sharedUser: true })`: for specs that need
  // admin rights or assert on the seeded dataset's exact contents. While
  // active, a browser request that would write an account-level setting fails
  // the test (see the `context` override), so that user's settings stay
  // immutable and nothing else's read of them can be corrupted.
  sharedUser: [false, { option: true }],

  // The default auth state is the worker's own user. Only fills in a value
  // when none was configured: a spec's `test.use({ storageState })` (LOGGED_OUT,
  // an explicit path) bypasses this override entirely, as before.
  storageState: async ({ storageState, sharedUser, workerUser }, use) => {
    if (storageState !== undefined) return use(storageState);
    await use(sharedUser ? SHARED_STORAGE_STATE : workerUser.storageStatePath);
  },

  // The settings-mutation guard's recorded violations (issue #3468). Exposed
  // so isolation.spec.ts can assert that a write was actually blocked instead
  // of relying on test.fail(), which passed on *any* failure. Cleared by the
  // test once asserted, so the context fixture's teardown check still holds.
  // biome-ignore lint/correctness/noEmptyPattern: Playwright requires the fixture argument to be an object pattern
  guardViolations: async ({}, use) => {
    await use([]);
  },

  context: async ({ context, sharedUser, storageState, guardViolations }, use, testInfo) => {
    // Every spec fails on an uncaught exception in the page (v1.5.0 review):
    // only two specs listened for `pageerror`, so a crash a test did not
    // happen to assert on (the UI often still looks right) passed silently.
    const pageErrors: string[] = [];
    const watchPage = (p: Page) => {
      p.on('pageerror', (e) => pageErrors.push(`${p.url()}: ${e.message}`));
    };
    for (const p of context.pages()) watchPage(p);
    context.on('page', watchPage);

    // Only the shared user's own session is guarded: a LOGGED_OUT /
    // other-account context in a sharedUser describe is not that user.
    const guarded = sharedUser && storageState === SHARED_STORAGE_STATE;
    if (guarded) {
      await context.route(/\/api\/v1\//, async (route) => {
        const req = route.request();
        if (isSettingsMutation(req.method(), req.url())) {
          guardViolations.push(`${req.method()} ${req.url()}`);
          await route.abort('blockedbyclient');
          return;
        }
        await route.fallback();
      });
    }
    await use(context);
    expect(
      guardViolations,
      "the shared read-only user's account settings are immutable -- run this spec as a per-worker user (drop test.use({ sharedUser: true }))",
    ).toEqual([]);
    // A test that already failed keeps its own failure as the headline.
    if (
      testInfo.status === testInfo.expectedStatus &&
      !testInfo.annotations.some((a) => a.type === ALLOW_PAGE_ERRORS)
    ) {
      expect(
        pageErrors,
        `uncaught page error(s); fix the cause, or annotate the test with ${ALLOW_PAGE_ERRORS} and a reason`,
      ).toEqual([]);
    }
  },
});

/** The post-sign-in passkey offer dialog (see the `page` fixture below). */
export function passkeyOffer(page: Page): Locator {
  return page.getByRole('dialog', { name: 'Sign in faster with a passkey?' });
}

/**
 * Answers "Not now" to the one-time post-sign-in passkey offer
 * (PasskeyEnrollmentOffer) whenever it opens. It appears only after an async
 * passkey lookup, so it can land after the dashboard has rendered and block
 * whatever the page does next.
 *
 * The `page` fixture installs this for every test. A spec that builds its own
 * context with `browser.newContext()` bypasses the fixture, so it must call
 * this itself. A spec that exercises the offer itself calls
 * `page.removeLocatorHandler(passkeyOffer(page))` first.
 */
export async function dismissPasskeyOffer(page: Page): Promise<void> {
  await page.addLocatorHandler(passkeyOffer(page), async (dialog) => {
    await dialog.getByRole('button', { name: 'Not now' }).click();
  });
}

export const test = authTest.extend<{ page: Page }>({
  page: async ({ page }, use, testInfo) => {
    // A password sign-in queues the one-time "Sign in faster with a passkey?"
    // offer (PasskeyEnrollmentOffer). Answer "Not now" whenever it appears.
    await dismissPasskeyOffer(page);

    await use(page);

    // Don't pile a second, unrelated-looking a11y failure onto a test that
    // already failed for its own reason.
    if (testInfo.status !== testInfo.expectedStatus) return;

    if (testInfo.annotations.some((a) => a.type === SKIP_A11Y_SCAN)) return;

    // API-only tests (viteBuild.spec.ts's page.request.get() calls, ...)
    // request `page` but never navigate it -- scanning about:blank is pure
    // overhead, and a page torn down mid-test errors out of AxeBuilder.
    const url = page.isClosed() ? '' : page.url();
    if (!url || url === 'about:blank' || url.startsWith('chrome-error://')) return;

    // A test that ends right after opening a Menu/Snackbar/Dialog (a
    // perfectly normal place to stop -- the assertion it cared about is
    // already satisfied) can still leave MUI's Grow/Fade/Slide transition
    // mid-flight, which axe's color-contrast check samples honestly: the
    // *animating* opacity, not the settled one. document.getAnimations()
    // covers CSS transitions as well as script-driven ones, so this waits
    // out whatever's actually still running (capped, so a genuinely
    // long-running/looping animation can't hang the scan) rather than
    // guessing a fixed delay. Pinned by contactDetailLayout.spec.ts's mobile
    // overflow-menu case, which raced this before the wait existed.
    await page
      .evaluate(() =>
        Promise.race([
          Promise.all(document.getAnimations().map((a) => a.finished.catch(() => {}))),
          new Promise((resolve) => setTimeout(resolve, 500)),
        ]),
      )
      .catch(() => {});

    // Then wait out an *in-flight smooth scroll* -- e.g. the contact detail
    // jump nav's scrollIntoView({ behavior: 'smooth' }) (issue #614). A smooth
    // scroll is not a Web Animation, so it never shows up in
    // document.getAnimations() and the wait above returns immediately while the
    // page is still scrolling; axe then samples geometry at a random scroll
    // offset, and a position:sticky element (the jump nav) partially obscuring
    // an interactive target mid-scroll trips `target-size` at random. Resolve
    // on whichever comes first: a `scrollend` event, or the scroll position
    // holding steady across three consecutive animation frames (the fallback
    // for when nothing is scrolling at all, so `scrollend` never fires). Same
    // capped-timeout discipline as the animation wait -- a page that never
    // stops scrolling (an auto-advancing ticker) can't hang the scan.
    await page
      .evaluate(
        () =>
          new Promise<void>((resolve) => {
            const deadline = performance.now() + 1500;
            let done = false;
            const finish = () => {
              if (done) return;
              done = true;
              window.removeEventListener('scrollend', finish, true);
              resolve();
            };
            window.addEventListener('scrollend', finish, true);
            let last = `${window.scrollX},${window.scrollY}`;
            let stableFrames = 0;
            const tick = () => {
              if (done) return;
              const now = `${window.scrollX},${window.scrollY}`;
              stableFrames = now === last ? stableFrames + 1 : 0;
              last = now;
              if (stableFrames >= 3 || performance.now() > deadline) finish();
              else requestAnimationFrame(tick);
            };
            requestAnimationFrame(tick);
          }),
      )
      .catch(() => {});

    // Issue #3468: other workers' fixture accounts (e2e_w<index>_<run-id>) can
    // surface in directory/share pickers while this test ends. Mark the rows
    // that contain one and exclude only those regions from the teardown scan;
    // the rest of the page is still audited.
    const foreignAttr = 'data-e2e-foreign-fixture';
    let excluded = 0;
    try {
      excluded = await page
        .evaluate((attr) => {
          const re = /\be2e_w\d+_[0-9a-f]{8}\b/i;
          const nodes = new Set<Element>();
          const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
          for (let n = walker.nextNode(); n; n = walker.nextNode()) {
            if (!n.nodeValue || !re.test(n.nodeValue)) continue;
            const el = (n.parentElement?.closest(
              'li,[role="listitem"],tr,[role="row"],.MuiCard-root',
            ) ?? n.parentElement) as Element | null;
            if (el) nodes.add(el);
          }
          for (const el of nodes) el.setAttribute(attr, '');
          return nodes.size;
        }, foreignAttr)
        .catch(() => 0);
      await assertNoBlockingA11yViolations(
        page,
        undefined,
        excluded > 0 ? [`[${foreignAttr}]`] : [],
      );
    } finally {
      if (excluded > 0) {
        await page
          .evaluate((attr) => {
            for (const el of document.querySelectorAll(`[${attr}]`)) {
              el.removeAttribute(attr);
            }
          }, foreignAttr)
          .catch(() => {});
      }
    }
  },
});

// ---------------------------------------------------------------------------
// Uniqueness helpers — `Date.now()` alone is 1ms-resolution and nothing else,
// so two tests racing under `fullyParallel` (different worker processes, but
// scheduled close enough in wall-clock time) can generate the identical
// "unique" token. Mixing in Math.random() plus a per-process monotonic
// counter means two callers in the very same millisecond still diverge.
// ---------------------------------------------------------------------------
let uniqueCounter = 0;

/**
 * A short, collision-resistant token safe to embed in a name/email/username.
 * Base-36 rather than decimal specifically to stay compact: it feeds
 * makeThrowawayUser() below, and User.Username validates max=50, so a
 * verbose label (e.g. "isolation_share_thirdparty") plus the "e2e_" prefix
 * and separators already spends over half that budget before the token.
 */
export function uniqueToken(): string {
  uniqueCounter += 1;
  const randomPart = crypto.randomBytes(4).toString('base64url').slice(0, 6).toLowerCase();
  return `${Date.now().toString(36)}${randomPart}${uniqueCounter.toString(36)}`;
}

/**
 * A numeric-only unique suffix, for fields that must look like a phone
 * number (search.spec.ts's cross-format phone tests). Longer than `length`
 * internally so the requested tail is still unique even after truncation.
 */
export function uniqueDigits(length = 10): string {
  uniqueCounter += 1;
  const randomPart = crypto.randomInt(1_000_000_000).toString().padStart(9, '0');
  const raw = `${Date.now()}${randomPart}${uniqueCounter}`;
  return raw.slice(-length);
}

// ---------------------------------------------------------------------------
// Throwaway secondary accounts (isolation checks, contact-share recipients,
// ...) — always uniquely suffixed so two tests (or two runs) never fight over
// the same account, and always cleaned up via the admin API so nothing
// accumulates in the shared database across runs.
// ---------------------------------------------------------------------------
export interface ThrowawayUser {
  username: string;
  email: string;
  password: string;
}

/** Builds a never-reused throwaway account. Does not register it. */
export function makeThrowawayUser(label: string): ThrowawayUser {
  const token = uniqueToken();
  return {
    username: `e2e_${label}_${token}`,
    email: `e2e_${label}_${token}@example.com`,
    password: 'ThrowawayPass123!',
  };
}

/**
 * Deletes a throwaway account by username via the admin API, always as the
 * shared auto-admin `testuser` (the first registered account) -- NOT as the
 * calling test's own user, which under per-worker users (issue #1480) is an
 * ordinary non-admin account. DeleteUser is a real hard delete (the one
 * deliberate exception in CLAUDE.md's soft/hard-delete rules, precisely so a
 * torn-down account's username/email can be reused), so this leaves nothing
 * for a later run to skip over. Best-effort: cleanup never fails a test.
 */
export async function deleteThrowawayUser(username: string): Promise<void> {
  await deleteAccountAsAdmin(username);
}

/**
 * Logs a user in through the UI. Only needed by specs that explicitly start
 * logged out (the shared storageState already covers the common case).
 */
export async function loginUser(page: Page, credentials = TEST_USER): Promise<void> {
  await page.goto('/');

  // Already authenticated (e.g. shared storageState is active) — nothing to do.
  const dashboardHeading = page.getByRole('heading', { name: /dashboard/i });
  if (await dashboardHeading.isVisible({ timeout: 1000 }).catch(() => false)) {
    return;
  }

  await page.getByLabel(/username or email/i).fill(credentials.username);
  await page.getByLabel(/password/i).fill(credentials.password);
  await page.getByRole('button', { name: /login/i }).click();

  await expect(dashboardHeading).toBeVisible({ timeout: 15000 });
}

/**
 * Logs out through the account menu. #3289 replaced the standalone desktop
 * Logout button with the account menu at every breakpoint, so the trigger is
 * the only way to reach Logout now. Waits for the login screen afterwards.
 */
export async function logoutUser(page: Page): Promise<void> {
  // Exact: Settings also renders a "Delete my account" button.
  await page.getByRole('button', { name: 'Account', exact: true }).click();
  await page.getByRole('menuitem', { name: /logout/i }).click();
  await expect(page.getByRole('heading', { name: /login/i })).toBeVisible({ timeout: 10000 });
}

/**
 * Waits for a page's scrollHeight to hold steady across a few consecutive
 * checks, spaced 50ms apart. A generic "layout has stopped changing" signal.
 */
async function waitForHeightStable(page: Page, timeoutMs = 5000): Promise<void> {
  let lastHeight = -1;
  let stableChecks = 0;
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline && stableChecks < 3) {
    const height = await page.evaluate(() => document.documentElement.scrollHeight).catch(() => -1);
    if (height === lastHeight) {
      stableChecks++;
    } else {
      stableChecks = 0;
      lastHeight = height;
    }
    await page.waitForTimeout(50);
  }
}

/**
 * Waits for the page to finish its initial load: loading indicators gone,
 * then height holding steady. Two layers, because watching indicators alone
 * silently no-ops on several pages -- a real bug pinned down on the T36
 * branch by tracing actual click coordinates against actual button
 * positions in a failing CI run:
 *
 * 1. Indicators: both CircularProgress (`role="progressbar"`) and Skeleton
 *    (`.MuiSkeleton-root`, no ARIA role at all). ContactDetailPage,
 *    ContactsPage, NotesPage, ActivitiesPage and DashboardPage all gate
 *    their real content behind a Skeleton, not a progressbar, so watching
 *    only `[role="progressbar"]` (the old implementation) silently no-ops on
 *    them: `waitForSelector(..., {state: 'hidden'})` resolves instantly when
 *    the selector never matches anything, which is exactly what happens when
 *    the only progressbar on the page is App.tsx's per-route
 *    `<Suspense fallback={<CircularProgress/>}>` -- dead weight, since every
 *    page is a plain eager `import`, never `React.lazy()`, so Suspense never
 *    actually suspends on it.
 *
 * 2. Height stability: closes a gap layer 1 structurally cannot -- a section
 *    can defer its own fetch (e.g. ContactDetailPage's ConnectionsPanel,
 *    gated behind an IntersectionObserver) and render nothing at all, `null`,
 *    until that fetch starts. There is no indicator to watch for during that
 *    window; the only real signal is that the page is about to grow once the
 *    fetch lands.
 *
 * This much closes the *initial-load* race, but does not by itself make
 * every click safe: a section like ConnectionsPanel can still be triggered
 * fresh by a *later* scroll (e.g. a click's own scroll-into-view bringing it
 * within its `rootMargin`), shifting the page again well after this
 * function has already returned. That is a per-click race, not a page-load
 * one, and closing it here (e.g. by scrolling through the whole page first)
 * was tried and measured to still fail -- see `stableClick` below, which is
 * the layer that actually closes it, by re-checking immediately before each
 * click instead of trying to predict every async side effect in advance.
 */
export async function waitForLoading(page: Page): Promise<void> {
  await page
    .waitForFunction(
      () => {
        const isVisible = (el: Element) => {
          const rect = el.getBoundingClientRect();
          return rect.width > 0 && rect.height > 0;
        };
        // A *determinate* progress bar is content, not an indicator: MUI sets
        // aria-valuenow only when it is given a value. /system-status renders
        // the storage-usage bar, which a populated instance always has, so it
        // used to keep this predicate false on a page that had long finished
        // loading (and the timeout below was passed as the function argument,
        // which silently made it Playwright's 30s default).
        return ![...document.querySelectorAll('[role="progressbar"], .MuiSkeleton-root')].some(
          (el) => el.getAttribute('aria-valuenow') === null && isVisible(el),
        );
      },
      undefined,
      { timeout: 10000 },
    )
    .catch(() => {});

  await waitForHeightStable(page);
}

/**
 * #211: BulkActionsBar's "N selected" copy is now echoed into the app's
 * `aria-live="polite"` announcer region too (by design -- see the model
 * comment block at the top of App.tsx), so a plain `page.getByText('N
 * selected')` hits a Playwright strict-mode violation (two matches) the
 * moment the live region's text has updated. The visible bar renders its
 * copy as a `<p>`; the announcer region is a `<div aria-live="polite">` --
 * scope to the former.
 */
export function selectedText(page: Page, text: string | RegExp): Locator {
  return page.locator('p').filter({ hasText: text });
}

/**
 * Clicks a locator only once its on-screen position has held steady --
 * closes a click-time race `waitForLoading` structurally can't (see its own
 * doc comment): a section can still shift the page *during* a click's own
 * scroll-into-view, well after page load already settled, moving the target
 * out from under the cursor between mousedown and mouseup. Confirmed
 * directly on ContactDetailPage's Add Note button: instrumenting mousedown
 * vs. mouseup targets on a failing click showed mousedown correctly hitting
 * the button and mouseup 15-20ms later landing on a `MuiCardContent-root`
 * div instead -- the button had physically moved in that window. Waiting
 * for the *specific target's* position to stop changing immediately before
 * clicking closes this regardless of what's causing the shift, which
 * proved more reliable in practice than trying to preemptively trigger
 * every possible async side effect during `waitForLoading`.
 *
 * Prefer this over a plain `.click()` for any button that opens a dialog on
 * a page with dynamically-loaded sections above it (ContactDetailPage's
 * Add Note / Add Activity / Add Life Event and its life-event edit
 * affordance are the ones this was pinned down against).
 */
export async function stableClick(locator: Locator): Promise<void> {
  const page = locator.page();
  let lastPosition: { x: number; y: number } | null = null;
  let stableChecks = 0;
  const deadline = Date.now() + 5000;
  while (Date.now() < deadline && stableChecks < 3) {
    // Explicit per-call timeouts, not just the loop's own deadline: without
    // one, scrollIntoViewIfNeeded/boundingBox on a locator that never
    // resolves (e.g. an option in a dropdown that isn't actually open --
    // its own real bug, not something this loop can wait out) hangs inside
    // that single await, past this loop's 5s budget, until the *test's*
    // outer timeout eventually force-closes the page -- which reports a
    // useless "Target page ... has been closed" instead of the real error.
    await locator.scrollIntoViewIfNeeded({ timeout: 2000 }).catch(() => {});
    const box = await locator.boundingBox({ timeout: 2000 }).catch(() => null);
    if (box && lastPosition && box.x === lastPosition.x && box.y === lastPosition.y) {
      stableChecks++;
    } else {
      stableChecks = 0;
    }
    lastPosition = box ? { x: box.x, y: box.y } : null;
    await page.waitForTimeout(50);
  }
  await locator.click();
}

/**
 * Types a query into the contacts search box and waits for the *debounced*
 * search to be committed and served before returning.
 *
 * Issue #1911: this used to fill the box (and press Enter, which the field
 * ignores) and return immediately. ContactsPage debounces the field into the
 * URL's `?search=` param after 300 ms, and that pending write can land while a
 * test is already interacting with the still-unfiltered list -- in the flaky
 * `should navigate to contact detail`, the click on the (already visible)
 * seeded "Alice Johnson" card raced the debounced URL replace and the
 * navigation was lost (`/contacts?search=Alice`, not `/contacts/<id>`).
 * Waiting for the request the debounce fires guarantees the write has landed;
 * waiting for the response also keeps callers from acting on the previous
 * query's rows. The caller still asserts whatever it needs is visible.
 */
export async function searchContact(page: Page, query: string): Promise<void> {
  const searchInput = page.getByRole('textbox', { name: 'Search contacts…', exact: true });
  const term = query.trim();
  const alreadyCommitted = new URL(page.url()).searchParams.get('search') === term;

  const responsePromise = alreadyCommitted
    ? null
    : page.waitForResponse(
        (response) => {
          if (response.request().method() !== 'GET') return false;
          const url = new URL(response.url());
          return url.pathname.endsWith('/contacts') && url.searchParams.get('search') === term;
        },
        { timeout: 15000 },
      );

  await searchInput.fill(query);
  await searchInput.press('Enter');
  await responsePromise;
  // Belt and braces when the query was already committed (no new request) and
  // to surface a debounce that never wrote the URL instead of failing later in
  // an unrelated-looking assertion.
  await page.waitForFunction(
    (q) => new URL(window.location.href).searchParams.get('search') === q,
    term,
    { timeout: 15000 },
  );
  await waitForLoading(page);
}

/**
 * Types a query into the entities list's "Search by name" box and waits for
 * the *debounced* request it fires to be served before returning.
 *
 * Same class of race as `searchContact` (#1911), and found the same way: the
 * 2026-11-20 nightly (#2856) failed `entities.spec.ts`'s "link a contact as
 * primary..." with the page still sitting on `/entities` -- no
 * `GET /api/v1/entities/<id>` ever reached the backend, so the click on the
 * freshly listed row simply never navigated. EntitiesPage debounces the box
 * into `useEntityList`'s `q` after 350 ms, and `useEntityList` empties the
 * list while the new query loads (`setEntities([])` in its effect): filling
 * and clicking straight away lets the click land in that window, the row is
 * unmounted between mousedown and mouseup, and the click lands on nothing.
 * Waiting for the request the debounce fires means the list under the cursor
 * is the query's own result set, not one that is about to be replaced;
 * callers still assert whatever they need is visible (`stableClick` covers
 * any residual settle).
 */
export async function searchEntity(page: Page, query: string): Promise<void> {
  const searchInput = page.getByLabel('Search by name');
  const term = query.trim();
  const responsePromise = page.waitForResponse(
    (response) => {
      if (response.request().method() !== 'GET') return false;
      const url = new URL(response.url());
      return url.pathname.endsWith('/entities') && url.searchParams.get('q') === term;
    },
    { timeout: 15000 },
  );

  await searchInput.fill(query);
  await responsePromise;
  await waitForLoading(page);
}

// ---------------------------------------------------------------------------
// API helpers — used to set up and tear down data without driving the UI.
// ---------------------------------------------------------------------------

export interface CreatedContact {
  ID: number;
  uid: string;
  firstname: string;
  lastname: string;
}

/**
 * Creates a throwaway contact via the API. Names are prefixed so global-setup
 * can sweep up any that leak when a test crashes mid-run.
 */
export async function createTestContact(
  request: APIRequestContext,
  overrides: Record<string, unknown> = {},
): Promise<CreatedContact> {
  const firstname =
    (overrides.firstname as string | undefined) ?? `${E2E_CONTACT_PREFIX}${uniqueToken()}`;
  const lastname = (overrides.lastname as string | undefined) ?? 'Temp';
  const response = await request.post(`${API_BASE_URL}/contacts`, {
    data: toContactRecordInput({ firstname, lastname, ...overrides }),
  });
  expect(response.ok(), `failed to create test contact: ${response.status()}`).toBeTruthy();
  // The API wraps the created contact: { contact: {...} }. The nested
  // ContactRecordResponse doesn't carry flat firstname/lastname/ID fields
  // (see src/api/contacts.ts's toLegacyContact for the full mapping), so
  // this echoes back what was actually sent rather than re-deriving it.
  const body = await response.json();
  const created = body.contact || body;
  return { ID: created.id ?? created.ID, uid: created.uid, firstname, lastname };
}

/**
 * Deletes a contact via the API. Safe to call in finally/afterEach blocks.
 */
export async function deleteTestContact(
  request: APIRequestContext,
  id: number | string,
): Promise<void> {
  await request.delete(`${API_BASE_URL}/contacts/${id}`).catch(() => {});
}

/**
 * #2175: Shares, Audit log, Data, Users, System events and System status are
 * sub-items of the Settings nav group, collapsed unless the current page is
 * inside it. Open the group (if needed) and click the sub-item, so specs do not
 * depend on the old flat nav.
 *
 * #2436: MUI's Collapse flips `aria-expanded` immediately but animates the
 * group's height for up to ~225ms. Clicking a sub-item mid-animation raced the
 * reflow (and the Drawer's scroll-into-view), so the click landed on a
 * neighbour -- on Firefox the failed run clicked Shares instead of Audit log
 * and the URL never left `/`. MUI sets the root's inline height to `auto` only
 * once the enter transition finishes, so wait for that, then use `stableClick`
 * (which additionally pins the link's on-screen position before clicking).
 */
export async function openSettingsNavLink(page: Page, name: string): Promise<void> {
  const toggle = page.getByRole('button', { name: 'Settings sub-pages' });
  if ((await toggle.getAttribute('aria-expanded')) !== 'true') {
    const groupId = await toggle.getAttribute('aria-controls');
    await toggle.click();
    if (groupId) {
      await expect
        .poll(
          () =>
            page.evaluate((id) => document.getElementById(id)?.style.height === 'auto', groupId),
          { message: `Settings nav group ${groupId} did not finish expanding` },
        )
        .toBe(true);
    }
  }
  await stableClick(page.getByRole('link', { name, exact: true }));
}
