import type { Page } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  expect,
  MIN_TOUCH_TARGET_BOX_PX,
  test,
  waitForLoading,
} from './fixtures';

// #3844 (ADR 0050): Contacts, Network and Map are three views of the same
// contacts. The switcher is rendered on all three routes, the routes and drawer
// entries stay unchanged, and it never becomes a second navigation landmark.

const PAGES = [
  { path: '/contacts', current: 'List' },
  { path: '/network', current: 'Network' },
  { path: '/map', current: 'Map' },
] as const;

function peopleViews(page: Page) {
  return page.getByRole('group', { name: 'People views' });
}

test('Contacts view switcher navigates List -> Network -> Map -> List with aria-current on the current view', async ({
  page,
}) => {
  await page.goto('/contacts');
  await waitForLoading(page);

  const switcher = peopleViews(page);
  await expect(switcher.getByRole('link', { name: 'List', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );
  await expect(switcher.getByRole('link', { name: 'Network', exact: true })).not.toHaveAttribute(
    'aria-current',
  );
  await expect(switcher.getByRole('link', { name: 'Map', exact: true })).not.toHaveAttribute(
    'aria-current',
  );

  await switcher.getByRole('link', { name: 'Network', exact: true }).click();
  await expect(page).toHaveURL(/\/network$/);
  await expect(switcher.getByRole('link', { name: 'Network', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );
  await expect(switcher.getByRole('link', { name: 'List', exact: true })).not.toHaveAttribute(
    'aria-current',
  );

  await switcher.getByRole('link', { name: 'Map', exact: true }).click();
  await expect(page).toHaveURL(/\/map$/);
  await expect(switcher.getByRole('link', { name: 'Map', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );

  await switcher.getByRole('link', { name: 'List', exact: true }).click();
  await expect(page).toHaveURL(/\/contacts$/);
  await expect(switcher.getByRole('link', { name: 'List', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );
});

test('the People views switcher adds no second navigation landmark and sits outside the drawer nav', async ({
  page,
}) => {
  for (const { path } of PAGES) {
    await page.goto(path);
    await waitForLoading(page);
    await expect(page.getByRole('navigation')).toHaveCount(1);
    const group = peopleViews(page);
    await expect(group).toBeVisible();
    expect(await group.evaluate((el) => el.closest('nav'))).toBeNull();
  }
});

test.describe('375px Contacts view switcher', () => {
  test.use({ viewport: { width: 375, height: 812 } });

  for (const { path } of PAGES) {
    test(`${path} has no horizontal scroll and 44px switcher targets`, async ({ page }) => {
      await page.goto(path);
      await waitForLoading(page);

      expect(
        await page.evaluate(
          () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
        ),
      ).toBeLessThanOrEqual(1);

      const links = peopleViews(page).getByRole('link');
      await expect(links).toHaveCount(3);
      for (let i = 0; i < 3; i += 1) {
        const box = await links.nth(i).boundingBox();
        expect(box, `switcher target ${i} has no box`).not.toBeNull();
        expect(box?.height ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);
        expect(box?.width ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);
        expect(box?.x ?? -1).toBeGreaterThanOrEqual(0);
        expect((box?.x ?? 0) + (box?.width ?? 0)).toBeLessThanOrEqual(375.5);
      }

      await assertNoBlockingA11yViolations(page);
    });
  }
});
