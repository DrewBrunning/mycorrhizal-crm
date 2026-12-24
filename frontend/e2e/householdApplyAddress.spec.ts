import type { APIRequestContext, Page } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  createTestContact,
  deleteTestContact,
  expect,
  MIN_TOUCH_TARGET_BOX_PX,
  test,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// #3852 / ADR 0051: the web "Apply address to members" dialog drives the
// preview-then-apply endpoint against the real server. The component tests
// cover the outcome matrix; this spec proves the shipped bundle applies the
// address, keeps focus, and is accessible at both desktop and phone widths.

interface SeededContact {
  ID: number;
  uid: string;
  firstname: string;
  lastname: string;
}

interface SeededHousehold {
  householdId: string;
  name: string;
  addressLine: string;
  members: SeededContact[];
}

async function addMember(
  request: APIRequestContext,
  householdId: string,
  vcardUid: string,
): Promise<void> {
  const response = await request.post(`${API_BASE_URL}/households/${householdId}/members`, {
    data: { member_vcard_uid: vcardUid, role: 'adult' },
  });
  expect(response.ok(), `seed household member failed: ${response.status()}`).toBeTruthy();
}

async function seedHousehold(
  page: Page,
  options: { sensitive?: boolean } = {},
): Promise<SeededHousehold> {
  const suffix = uniqueToken();
  const addressLine = `${suffix} Main St`;
  const address = {
    components: [
      { kind: 'name', value: addressLine },
      { kind: 'locality', value: 'Springfield' },
      { kind: 'region', value: 'IL' },
      { kind: 'postcode', value: '62704' },
    ],
  };
  const first = await createTestContact(page.request, {
    firstname: `E2EApplyA${suffix}`,
    lastname: 'Address',
    ...(options.sensitive
      ? {
          addresses: [
            {
              type: 'home',
              street: addressLine,
              city: 'Springfield',
              region: 'IL',
              postal: '62704',
              sensitivity: 'private',
            },
          ],
        }
      : {}),
  });
  const second = await createTestContact(page.request, {
    firstname: `E2EApplyB${suffix}`,
    lastname: 'Address',
  });

  const name = `E2E Apply Address ${suffix}`;
  const created = await page.request.post(`${API_BASE_URL}/households`, {
    data: { name, type: 'family_unit', address },
  });
  expect(
    created.ok(),
    `seed household failed: ${created.status()} ${await created.text()}`,
  ).toBeTruthy();
  const householdId = ((await created.json()).household as { id: string }).id;

  await addMember(page.request, householdId, first.uid);
  await addMember(page.request, householdId, second.uid);
  return { householdId, name, addressLine, members: [first, second] };
}

async function cleanupHousehold(page: Page, seeded: SeededHousehold): Promise<void> {
  await page.request.delete(`${API_BASE_URL}/households/${seeded.householdId}`).catch(() => {});
  for (const member of seeded.members) {
    await deleteTestContact(page.request, member.ID);
  }
}

function householdCard(page: Page, name: string) {
  return page
    .locator('.MuiPaper-root')
    .filter({ has: page.getByRole('button', { name: `Edit ${name}`, exact: true }) });
}

test.describe('Apply address to members dialog', () => {
  test('previews, applies the address to both members, and restores focus on close', async ({
    page,
  }) => {
    const seeded = await seedHousehold(page);
    try {
      await page.goto('/households');
      await waitForLoading(page);

      const card = householdCard(page, seeded.name);
      const opener = card.getByRole('button', { name: 'Apply address to members', exact: true });
      await opener.click();

      const dialog = page.getByRole('dialog', { name: 'Apply address to members' });
      await expect(dialog).toBeVisible();
      await expect(dialog.getByText('Will add')).toHaveCount(2);

      const [applyResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'POST' &&
            new URL(candidate.url()).pathname.endsWith(
              `/api/v1/households/${seeded.householdId}/apply-address`,
            ),
        ),
        dialog.getByRole('button', { name: 'Apply', exact: true }).click(),
      ]);
      expect(applyResponse.ok(), `apply failed: ${applyResponse.status()}`).toBeTruthy();
      await expect(dialog.getByText('Added')).toHaveCount(2);
      await expect(dialog.getByRole('button', { name: 'Apply', exact: true })).toHaveCount(0);

      // The persisted contacts now carry the household address as a home entry.
      for (const member of seeded.members) {
        const response = await page.request.get(`${API_BASE_URL}/contacts/${member.ID}`);
        expect(response.ok()).toBeTruthy();
        const record = (await response.json()) as {
          card?: {
            addresses?: Array<{ contexts?: string[]; components?: Array<{ value: string }> }>;
          };
        };
        const home = (record.card?.addresses ?? []).find((a) => a.contexts?.includes('home'));
        expect(home, `${member.firstname} has a home address`).toBeTruthy();
        expect((home?.components ?? []).map((c) => c.value)).toContain(seeded.addressLine);
      }

      await dialog.getByRole('button', { name: 'Close', exact: true }).click();
      await expect(dialog).toBeHidden();
      await expect(opener).toBeFocused();
    } finally {
      await cleanupHousehold(page, seeded);
    }
  });

  for (const viewport of [
    { width: 1280, height: 900 },
    { width: 375, height: 812 },
  ]) {
    for (const theme of ['light', 'dark'] as const) {
      test(`sensitive-source dialog is accessible at ${viewport.width}px (${theme})`, async ({
        page,
      }) => {
        const seeded = await seedHousehold(page, { sensitive: true });
        try {
          await page.setViewportSize(viewport);
          await page.addInitScript(
            (value) => localStorage.setItem('themePreference', value),
            theme,
          );
          await page.goto('/households');
          await waitForLoading(page);

          await householdCard(page, seeded.name)
            .getByRole('button', { name: 'Apply address to members', exact: true })
            .click();
          const dialog = page.getByRole('dialog', { name: 'Apply address to members' });
          await expect(dialog).toBeVisible();
          await expect(dialog.getByRole('checkbox')).toBeVisible();
          await expect(dialog.getByRole('button', { name: 'Apply', exact: true })).toBeDisabled();

          await assertNoBlockingA11yViolations(page, '[role="dialog"]');

          const overflow = await page.evaluate(
            () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
          );
          expect(
            overflow,
            `page overflows horizontally at ${viewport.width}px`,
          ).toBeLessThanOrEqual(1);
          const dialogOverflow = await dialog.evaluate((el) => el.scrollWidth - el.clientWidth);
          expect(dialogOverflow, 'dialog content overflows horizontally').toBeLessThanOrEqual(1);

          for (const button of await dialog.locator('button').all()) {
            const box = await button.boundingBox();
            expect(box, 'button has a box').not.toBeNull();
            expect(box?.height ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);
            expect(box?.width ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);
            expect(box?.x ?? -1).toBeGreaterThanOrEqual(0);
            expect((box?.x ?? 0) + (box?.width ?? 0)).toBeLessThanOrEqual(viewport.width + 0.5);
          }
          for (const label of await dialog.locator('label').all()) {
            const box = await label.boundingBox();
            expect(box, 'labelled control row has a box').not.toBeNull();
            expect(box?.height ?? 0).toBeGreaterThanOrEqual(MIN_TOUCH_TARGET_BOX_PX);
          }
        } finally {
          await cleanupHousehold(page, seeded);
        }
      });
    }
  }
});
