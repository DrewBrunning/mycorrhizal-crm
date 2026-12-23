import type { Locator, Page } from '@playwright/test';
import { expect, test, waitForLoading } from './fixtures';

// ADR 0050 §6: Settings is a hub of the eight Android configuration groups, in
// Android's order. These journeys drive the hub, every group page, the drawer
// and the admin view through the shipped bundle (#3893, part of #3877). Card
// placement on each page belongs to the vitest suites of those pages.

/** [title, path] in ADR order. Administration is offered to admins only. */
const MEMBER_GROUPS = [
  ['Account', '/settings/account'],
  ['Appearance', '/settings/appearance'],
  ['Privacy & security', '/settings/privacy'],
  ['Contacts & fields', '/settings/contacts-fields'],
  ['Tracking & notifications', '/settings/tracking'],
  ['Integrations', '/settings/integrations'],
  ['About', '/settings/about'],
] as const;
const ADMINISTRATION = ['Administration', '/settings/administration'] as const;
const ADMIN_GROUPS = [...MEMBER_GROUPS.slice(0, -1), ADMINISTRATION, ...MEMBER_GROUPS.slice(-1)];

type Destination = readonly [title: string, path: string];

/** The page whose level-1 heading is exactly `title` is open at exactly `path`. */
async function expectPage(page: Page, [title, path]: Destination): Promise<void> {
  await expect(page).toHaveURL(path);
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(title);
}

/** The cards of a link-list page, as [title, path], in document order. */
async function expectCards(page: Page, expected: readonly Destination[]): Promise<void> {
  const cards = page.getByRole('main').getByRole('link');
  await expect(cards.getByRole('heading', { level: 2 })).toHaveText(expected.map(([t]) => t));
  await expect(cards).toHaveCount(expected.length);
  for (const [index, [, path]] of expected.entries()) {
    await expect(cards.nth(index)).toHaveAttribute('href', path);
  }
}

/** The card whose heading is exactly `title` (its link name also carries the description). */
function card(page: Page, title: string): Locator {
  return page
    .getByRole('main')
    .getByRole('link')
    .filter({ has: page.getByRole('heading', { level: 2, name: title, exact: true }) });
}

function drawer(page: Page): Locator {
  return page.getByRole('navigation', { name: 'Main navigation' });
}

/** The links inside the drawer's open Settings group, in order. */
async function expectDrawerSettingsGroup(
  page: Page,
  expected: readonly Destination[],
): Promise<void> {
  const chevron = drawer(page).getByRole('button', { name: 'Settings sub-pages' });
  await expect(chevron).toHaveAttribute('aria-expanded', 'true');
  const groupId = await chevron.getAttribute('aria-controls');
  const links = page.locator(`[id="${groupId}"]`).getByRole('link');
  await expect(links).toHaveText(expected.map(([title]) => title));
  for (const [index, [, path]] of expected.entries()) {
    await expect(links.nth(index)).toHaveAttribute('href', path);
  }
}

test.describe('Settings hub and sub-pages', () => {
  test('a non-admin hub links every non-admin group to its sub-page', async ({ page }) => {
    await page.goto('/settings');
    await waitForLoading(page);
    await expectPage(page, ['Settings', '/settings']);
    await expectCards(page, MEMBER_GROUPS);
    // Page-wide: also checks the drawer hides Administration from members.
    await expect(page.getByRole('link', { name: /Administration/ })).toHaveCount(0);
  });

  // #3893 TC2, for every card rather than Appearance alone.
  for (const group of MEMBER_GROUPS) {
    test(`TC2: clicking the ${group[0]} card opens its page, and Back returns to the hub`, async ({
      page,
    }) => {
      await page.goto('/settings');
      await waitForLoading(page);
      await card(page, group[0]).click();
      await expectPage(page, group);
      await waitForLoading(page);

      await page.goBack();
      await expectPage(page, ['Settings', '/settings']);
    });
  }

  // Bookmarks and reloads: the server must serve the SPA for each URL.
  for (const group of MEMBER_GROUPS) {
    test(`a direct load of ${group[1]} opens ${group[0]}`, async ({ page }) => {
      await page.goto(group[1]);
      await waitForLoading(page);
      await expectPage(page, group);
    });
  }

  test('TC4: the drawer Settings link opens the hub and lists the same groups', async ({
    page,
  }) => {
    await page.goto('/contacts');
    await waitForLoading(page);
    await drawer(page).getByRole('link', { name: 'Settings', exact: true }).click();
    await expectPage(page, ['Settings', '/settings']);
    await expectCards(page, MEMBER_GROUPS);
    await expectDrawerSettingsGroup(page, MEMBER_GROUPS);
  });

  test('contacts and fields lists field visibility, custom fields and link types', async ({
    page,
  }) => {
    await page.goto('/settings/contacts-fields');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: 'Contacts & fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Contact Fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Custom Fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Link types' })).toBeVisible();
  });

  test('about renders the build version card', async ({ page }) => {
    await page.goto('/settings/about');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: 'About' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'About' })).toBeVisible();
    await expect(page.getByText('Version', { exact: true })).toBeVisible();
  });

  // ADR 0050 §6 "Not Settings": these left the Settings group but kept their URLs.
  for (const destination of [
    ['Data', '/settings/data'],
    ['Contact Shares', '/shares'],
    ['Audit log', '/audit'],
    ['Organisations, places & pets', '/entities'],
  ] as const) {
    test(`${destination[1]} still opens its own page`, async ({ page }) => {
      await page.goto(destination[1]);
      await waitForLoading(page);
      await expectPage(page, destination);
    });
  }
});

test.describe('Administration as a non-admin (#3970)', () => {
  test('TC3: opening it lands on the dashboard, and Back returns to the page before it', async ({
    page,
  }) => {
    await page.goto('/contacts');
    await waitForLoading(page);
    await expectPage(page, ['Contacts', '/contacts']);

    await page.goto(ADMINISTRATION[1]);
    await expectPage(page, ['Dashboard', '/']);
    await waitForLoading(page);

    await page.goBack();
    await expectPage(page, ['Contacts', '/contacts']);
  });
});

test.describe('Settings as an admin (#3893)', () => {
  // The shared `testuser` is the auto-admin; per-worker users are not.
  test.use({ sharedUser: true });

  test('the hub and the drawer both list all eight groups', async ({ page }) => {
    await page.goto('/settings');
    await waitForLoading(page);
    await expectPage(page, ['Settings', '/settings']);
    await expectCards(page, ADMIN_GROUPS);
    await expectDrawerSettingsGroup(page, ADMIN_GROUPS);
  });

  test('TC3: Administration links to users, system events and system status', async ({ page }) => {
    await page.goto('/settings');
    await waitForLoading(page);
    await card(page, 'Administration').click();
    await expectPage(page, ADMINISTRATION);
    await expectCards(page, [
      ['Users', '/users'],
      ['System events', '/system-events'],
      ['System status', '/system-status'],
    ]);
  });

  test('a direct load of /settings/administration opens it', async ({ page }) => {
    await page.goto(ADMINISTRATION[1]);
    await waitForLoading(page);
    await expectPage(page, ADMINISTRATION);
  });
});
