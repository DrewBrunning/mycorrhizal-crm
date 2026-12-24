import type { Page } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  expect,
  MIN_TOUCH_TARGET_BOX_PX,
  test,
  waitForLoading,
} from './fixtures';

// #3845 (ADR 0050): Circles, Tags and Households share one Groups switcher.
// /circles keeps ?tab= for Tags, /households stays its own route, and the
// switcher never becomes a second navigation landmark.

const PAGES = [
  { path: '/circles', current: 'Circles' },
  { path: '/circles?tab=tags', current: 'Tags' },
  { path: '/households', current: 'Households' },
] as const;

function groupViews(page: Page) {
  return page.getByRole('group', { name: 'Group views' });
}

test('Groups switcher keeps ?tab= for Tags and navigates between Circles, Tags and Households', async ({
  page,
}) => {
  await page.goto('/households');
  await waitForLoading(page);

  const switcher = groupViews(page);
  await expect(switcher.getByRole('link', { name: 'Households', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );
  await expect(switcher.getByRole('link', { name: 'Tags', exact: true })).not.toHaveAttribute(
    'aria-current',
  );

  await switcher.getByRole('link', { name: 'Tags', exact: true }).click();
  await expect(page).toHaveURL(/\/circles\?tab=tags$/);
  await expect(switcher.getByRole('link', { name: 'Tags', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );
  await expect(switcher.getByRole('link', { name: 'Circles', exact: true })).not.toHaveAttribute(
    'aria-current',
  );

  await switcher.getByRole('link', { name: 'Households', exact: true }).click();
  await expect(page).toHaveURL(/\/households$/);

  await page.goto('/circles');
  await waitForLoading(page);
  await expect(switcher.getByRole('link', { name: 'Circles', exact: true })).toHaveAttribute(
    'aria-current',
    'page',
  );

  await switcher.getByRole('link', { name: 'Households', exact: true }).click();
  await expect(page).toHaveURL(/\/households$/);
});

test('the Group views switcher adds no second navigation landmark and sits outside the drawer nav', async ({
  page,
}) => {
  for (const { path } of PAGES) {
    await page.goto(path);
    await waitForLoading(page);
    await expect(page.getByRole('navigation')).toHaveCount(1);
    const group = groupViews(page);
    await expect(group).toBeVisible();
    expect(await group.evaluate((el) => el.closest('nav'))).toBeNull();
  }
});

test.describe('375px Groups switcher', () => {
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

      const links = groupViews(page).getByRole('link');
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
