import type { Page } from '@playwright/test';
import { expect, test, waitForLoading } from './fixtures';

// #3047: the Contacts search/filter block is a bounded Surface -- a visible
// border, rounded corners, and padding between its edge and the first control.
const MIN_PADDING_PX = 12;

async function filterBlockMetrics(page: Page) {
  return page.evaluate(() => {
    const block = document.querySelector<HTMLElement>('[data-surface="panel"]');
    const first = block?.querySelector<HTMLElement>('.MuiOutlinedInput-root, button');
    if (!block || !first) return null;
    const b = getComputedStyle(block);
    const edge = block.getBoundingClientRect();
    const control = first.getBoundingClientRect();
    return {
      borderWidth: Number.parseFloat(b.borderTopWidth),
      radius: Number.parseFloat(b.borderTopLeftRadius),
      padLeft: control.left - edge.left,
      padTop: control.top - edge.top,
    };
  });
}

for (const [label, width, height] of [
  ['1280px', 1280, 800],
  ['375px', 375, 812],
] as const) {
  test(`Contacts filter block is bounded and padded at ${label}`, async ({ page }) => {
    await page.setViewportSize({ width, height });
    await page.goto('/contacts');
    await waitForLoading(page);
    await expect(page.getByLabel(/search/i).first()).toBeVisible();

    const m = await filterBlockMetrics(page);
    expect(m).not.toBeNull();
    expect(m?.borderWidth).toBeGreaterThan(0);
    expect(m?.radius).toBeGreaterThan(0);
    expect(m?.padLeft).toBeGreaterThanOrEqual(MIN_PADDING_PX);
    expect(m?.padTop).toBeGreaterThanOrEqual(MIN_PADDING_PX);
  });
}
