import { createTestContact, deleteTestContact, expect, test, waitForLoading } from './fixtures';

// T31: the contact detail page is one scrollable page grouped into a handful
// of anchor sections (Overview, People, Timeline, Cadence & follow-up, Gifts,
// External links) with a sticky in-page jump nav, instead of a tab strip.
// These specs pin the structure that replaced the tab navigation: every
// section is reachable with no tab click, the jump nav actually scrolls, and
// the page never overflows horizontally at phone width.
test.describe('Contact detail layout (T31)', () => {
  test('every grouped section is reachable and renders without any tab click', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const nav = page.getByRole('navigation', { name: /jump to section/i });
      await expect(nav).toBeVisible();
      for (const label of [
        'Overview',
        'People',
        'Timeline',
        'Cadence & follow-up',
        'Gifts',
        'External Links',
      ]) {
        await expect(nav.getByRole('link', { name: label, exact: true })).toBeVisible();
      }

      // Panels that used to be behind tabs now render inline, even for a bare
      // freshly-created contact.
      await expect(page.getByText('Preferences', { exact: true }).first()).toBeVisible();
      await expect(page.getByText('Relationships', { exact: true }).first()).toBeVisible();
      await expect(page.getByText('Life Events', { exact: true }).first()).toBeVisible();
      await expect(page.getByText(/no gift ideas or records yet/i)).toBeVisible();
      await expect(page.getByText('External Links', { exact: true }).first()).toBeVisible();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  // Regression guard for an unconditional render->fetch loop (measured at ~600
  // API requests during a single 1.3s test, sustained at 220-700 req/s from
  // page load until unmount). Root cause was one unstable dependency:
  // useContactFieldValues kept the caller's `notifier` in its useCallback deps,
  // and callers pass an inline `{ showError }` literal -- a new identity every
  // render -- so `refreshFieldValues` churned, the main fetch effect that lists
  // it as a dependency re-ran on every render, and its own setRecord/setNotes/
  // setActivities calls rendered again.
  //
  // Deliberately counts requests rather than pinning any one hook's deps: that
  // effect lists eight refresh callbacks, and any of them regressing the same
  // way reproduces the same loop. /users/me is the probe because the page
  // fetches it exactly once per pass of that effect and nothing else on the
  // page touches it. The effect legitimately runs twice per load (every
  // refresher keys on record?.uid / record?.id, which are undefined on mount
  // and only resolve after the effect's own setRecord), hence a bound rather
  // than an equality -- but a bound far below the hundreds a loop produces.
  test('does not re-fetch in a loop once the page has settled', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      let userFetches = 0;
      page.on('request', (req) => {
        if (req.url().includes('/api/v1/users/me')) userFetches++;
      });

      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      // Count only what happens *after* the page has settled, so the initial
      // load's legitimate passes aren't what the bound is measuring.
      const afterLoad = userFetches;
      await page.waitForTimeout(2000);
      const whileIdle = userFetches - afterLoad;

      expect(
        whileIdle,
        `contact detail page kept re-fetching while idle (${whileIdle} /users/me requests in 2s)`,
      ).toBeLessThan(3);
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('jump nav scrolls to the target section', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const nav = page.getByRole('navigation', { name: /jump to section/i });
      await nav.getByRole('link', { name: 'Gifts', exact: true }).click();

      await expect(page).toHaveURL(/#gifts$/);
      const scrolled = await page.evaluate(() => window.scrollY > 0);
      expect(scrolled).toBe(true);
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

test.describe('Contact detail at phone width (T31)', () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test('does not overflow the page horizontally', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await expect(
        page.getByRole('heading', { name: new RegExp(contact.firstname) }),
      ).toBeVisible();

      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth > window.innerWidth,
      );
      expect(overflow).toBe(false);
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

// Issue #3290: a contact opened directly by URL (notification, share,
// mycorrhizal://contacts/{id}) had no in-page route back -- only the sidebar,
// the mobile drawer or browser history. The back control is a route link, so
// it must land on the list even when there is no in-app history.
test.describe('Contact detail back link (#3290)', () => {
  test('a deep-linked contact can navigate back to the contacts list', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const back = page.getByRole('link', { name: 'All contacts', exact: true });
      await expect(back).toBeVisible();
      await expect(back).toHaveAttribute('href', '/contacts');

      await back.click();
      await expect(page).toHaveURL(/\/contacts$/);
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

// T45: the jump nav collapses to a Select dropdown below the md breakpoint.
test.describe('Contact detail jump-nav at mobile width (T45)', () => {
  test.use({ viewport: { width: 390, height: 844 } });

  test('renders a dropdown jump nav instead of a button row', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const nav = page.getByRole('navigation', { name: /jump to section/i });
      await expect(nav).toBeVisible();

      // At this narrow width, the nav should be a dropdown (combobox), not a
      // row of link buttons.
      await expect(nav.getByRole('combobox')).toBeVisible();
      await expect(nav.getByRole('link')).not.toBeAttached();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('jump nav dropdown navigates to sections', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const nav = page.getByRole('navigation', { name: /jump to section/i });
      await expect(nav).toBeVisible();

      // Open the dropdown and select a section
      const select = nav.getByRole('combobox');
      await select.click();
      await page.getByRole('option', { name: 'Gifts' }).click();

      // The Select uses scrollIntoView({ behavior: 'smooth' }). Wait for the
      // target section to be visible and verify the page scrolled.
      await expect(page.getByText('Gifts').first()).toBeVisible();
      // The Gifts panel starts with "Gifts" heading — confirm the heading is
      // visible as evidence the scroll landed correctly.
      await expect(page.getByRole('heading', { name: 'Gifts' })).toBeVisible();

      // The automatic per-test axe scan runs after this body, on whatever the
      // scroll left behind. The sticky jump nav sits over whichever card the
      // smooth scroll stopped next to, and axe's target-size rule flags a
      // control that is partly behind it (#3635, Firefox lands a few px
      // differently from Chromium). Return to the top so the scan sees the
      // settled page, not a mid-scroll overlap.
      await page.evaluate(() => window.scrollTo({ top: 0, behavior: 'instant' }));
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

// v0.4.1: the header's action buttons (stay in touch / merge / export /
// archive) must collapse into the overflow menu below the md breakpoint,
// because they overflow the viewport at mid sizes well before phone width.
// This is a viewport-driven regression — the mocked-matchMedia unit test
// cannot reproduce it, so it needs a real layout width.
test.describe('Contact header action overflow (v0.4.1)', () => {
  // 800px is below md (900px) but well above phone width — the exact range
  // where the buttons used to overflow instead of collapsing.
  test.use({ viewport: { width: 800, height: 900 } });

  test('collapses the action buttons into the overflow menu below md', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      // The overflow menu button is present; the standalone text buttons are not.
      await expect(page.getByLabel('Actions')).toBeVisible();
      await expect(page.getByText('Export vCard')).not.toBeVisible();
      await expect(page.getByText('Stay in Touch')).not.toBeVisible();

      // Opening the menu exposes the actions.
      await page.getByLabel('Actions').click();
      await expect(page.getByText('Stay in Touch')).toBeVisible();
      await expect(page.getByText('Export as vCard 4.0')).toBeVisible();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

test.describe('Contact header actions at desktop', () => {
  // Default Playwright viewport (1280x720) is above lg — the primary actions
  // render inline and everything else lives behind the "More" menu (#1782).
  test('keeps primary actions inline and the rest behind More', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      await expect(page.getByText('Stay in Touch')).toBeVisible();
      await expect(page.getByText('Prep view')).toBeVisible();
      await expect(page.getByText('Share Contact')).toBeVisible();
      await expect(page.getByRole('button', { name: 'More' })).toBeVisible();
      // Export now lives in the More menu, not as a standalone button, and the
      // narrow-layout icon trigger is not mounted at this width.
      await expect(page.getByText('Export vCard')).not.toBeVisible();
      await expect(page.getByLabel('Actions')).not.toBeAttached();

      await page.getByRole('button', { name: 'More' }).click();
      const menu = page.getByRole('menu');
      await expect(menu).toBeVisible();
      await expect(menu.getByRole('menuitem', { name: 'vCard 4.0' })).toBeVisible();
      await expect(menu.getByRole('menuitem', { name: 'Merge' })).toBeVisible();
      // Issue #2192: "This is me" sits at the very bottom, after Delete.
      const items = menu.getByRole('menuitem');
      await expect(items.nth(-2)).toHaveText('Delete Contact');
      await expect(items.last()).toHaveText('This is me');
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
