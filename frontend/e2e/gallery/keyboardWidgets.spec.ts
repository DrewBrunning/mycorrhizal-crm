import { expect, test } from '@playwright/test';

// The app-wide axe scans prove names/roles, but not the keyboard behaviour of
// composite widgets. axe cannot see arrow keys, roving tabindex, Home/End or
// Escape. This matrix exercises the four widget families whose keyboard model
// differs from Tab order, on the gallery's static build.
const GALLERY = '/gallery.html?theme=mycorrhizal&mode=light';

test.beforeEach(async ({ page }) => {
  await page.goto(GALLERY);
  await expect(page.getByTestId('gallery-title')).toBeVisible();
});

test('tabs use a roving tabindex and arrow/Home/End keys move selection', async ({ page }) => {
  const overview = page.getByRole('tab', { name: 'Overview' });
  const notes = page.getByRole('tab', { name: 'Notes' });
  const activities = page.getByRole('tab', { name: 'Activities' });

  await overview.focus();
  await page.keyboard.press('ArrowRight');
  await expect(notes).toBeFocused();
  // MUI moves focus with the arrow keys and activates with Enter/Space.
  await page.keyboard.press('Enter');
  await expect(notes).toHaveAttribute('aria-selected', 'true');

  await page.keyboard.press('End');
  await expect(activities).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(activities).toHaveAttribute('aria-selected', 'true');

  await page.keyboard.press('Home');
  await expect(overview).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(overview).toHaveAttribute('aria-selected', 'true');

  // The focused tab is the one in the Tab order; the others are roving -1.
  await expect(overview).toHaveAttribute('tabindex', '0');
  await expect(notes).toHaveAttribute('tabindex', '-1');
  await expect(activities).toHaveAttribute('tabindex', '-1');
});

test('select opens with arrows, honours End, and Escape restores focus', async ({ page }) => {
  const select = page.getByRole('combobox', { name: 'Country' });

  await select.focus();
  await page.keyboard.press('ArrowDown');
  const listbox = page.getByRole('listbox');
  await expect(listbox).toBeVisible();

  await page.keyboard.press('End');
  await page.keyboard.press('Enter');
  await expect(listbox).toBeHidden();
  await expect(select).toBeFocused();
  await expect(select).toHaveText(/Germany/);

  await page.keyboard.press('ArrowDown');
  await expect(listbox).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(listbox).toBeHidden();
  await expect(select).toBeFocused();
});

test('combobox opens with ArrowDown and Escape closes without losing focus', async ({ page }) => {
  const combo = page.getByRole('combobox', { name: 'Contact' });

  await combo.focus();
  await page.keyboard.press('ArrowDown');
  const listbox = page.getByRole('listbox');
  await expect(listbox).toBeVisible();

  await page.keyboard.press('Escape');
  await expect(listbox).toBeHidden();
  await expect(combo).toBeFocused();
});

test('menu supports arrows, Home/End, Escape and focus return', async ({ page }) => {
  const trigger = page.getByRole('button', { name: 'Open menu' });
  await trigger.click();
  const menu = page.locator('[role="menu"]').filter({ hasText: 'Menu item one' });
  await expect(menu).toBeVisible();

  const first = page.getByRole('menuitem', { name: 'Menu item one' });
  const second = page.getByRole('menuitem', { name: 'Menu item two' });
  await expect(first).toBeFocused();

  await page.keyboard.press('ArrowDown');
  await expect(second).toBeFocused();
  await page.keyboard.press('Home');
  await expect(first).toBeFocused();
  await page.keyboard.press('End');
  await expect(second).toBeFocused();

  await page.keyboard.press('Escape');
  await expect(menu).toBeHidden();
  await expect(trigger).toBeFocused();
});

test('dialog traps Tab, closes on Escape and returns focus to its trigger', async ({ page }) => {
  const trigger = page.getByRole('button', { name: 'Open dialog' });
  await trigger.click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();

  for (let press = 0; press < 8; press++) {
    await page.keyboard.press('Tab');
    const inDialog = await page.evaluate(
      () => document.activeElement?.closest('[role="dialog"]') !== null,
    );
    expect(inDialog, `Tab press ${press + 1} left the dialog`).toBe(true);
  }

  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await expect(trigger).toBeFocused();
});
