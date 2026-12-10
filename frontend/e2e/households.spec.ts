import type { APIRequestContext, Page } from '@playwright/test';
import {
  createTestContact,
  deleteTestContact,
  expect,
  test,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #3518 / parent #3467 item 4: households had backend deep tests and
// component tests but no Playwright journey driving the shipped bundle against
// the real server. This spec owns manual creation, member add/remove, rename
// (with a type change) and delete on /households, plus the contact-detail
// membership block. Every mutation is asserted on `GET /households/:id`, so a
// page that only updates local state cannot pass. The automatic per-test axe
// scan and uncaught-page-error gate in fixtures.ts cover the page and dialog.

interface Household {
  id: string;
  name: string;
  type: 'family_unit' | 'roommates' | 'other';
}

interface HouseholdMember {
  id: number;
  household_id: string;
  member_vcard_uid: string;
  role?: string;
}

async function getHousehold(
  request: APIRequestContext,
  id: string,
): Promise<{ household: Household; members: HouseholdMember[] }> {
  const response = await request.get(`${API_BASE_URL}/households/${id}`);
  expect(response.ok(), `failed to read household ${id}: ${response.status()}`).toBeTruthy();
  return response.json();
}

async function addMember(
  request: APIRequestContext,
  householdId: string,
  memberVCardUid: string,
): Promise<void> {
  const response = await request.post(`${API_BASE_URL}/households/${householdId}/members`, {
    data: { member_vcard_uid: memberVCardUid, role: 'adult' },
  });
  expect(response.ok(), `failed to seed household member: ${response.status()}`).toBeTruthy();
}

/** The Paper card whose edit control is named for `name`. */
function householdCard(page: Page, name: string) {
  return page
    .locator('.MuiPaper-root')
    .filter({ has: page.getByRole('button', { name: `Edit ${name}`, exact: true }) });
}

/** Adds a contact through the card's inline autocomplete and returns the POST. */
async function addMemberThroughUi(
  page: Page,
  name: string,
  contact: { firstname: string; lastname: string },
  householdId: string,
) {
  const card = householdCard(page, name);
  await card.getByRole('button', { name: 'Add Member', exact: true }).click();
  const search = card.getByPlaceholder(/Search contacts/);
  await search.fill(contact.lastname);
  const option = page.getByRole('option', {
    name: `${contact.firstname} ${contact.lastname}`,
    exact: true,
  });
  await expect(option).toBeVisible({ timeout: 15000 });
  const [response] = await Promise.all([
    page.waitForResponse(
      (candidate) =>
        candidate.request().method() === 'POST' &&
        new URL(candidate.url()).pathname.endsWith(`/api/v1/households/${householdId}/members`),
    ),
    option.click(),
  ]);
  return response;
}

test.describe('Households', () => {
  test('create a household, add and remove members, rename it, and delete it', async ({ page }) => {
    // The journey visits two contact details and the management page; on CI it
    // comfortably fits the default, but leave headroom for a slow runner.
    test.setTimeout(60_000);
    const token = uniqueToken();
    const name = `E2E Household ${token}`;
    const renamed = `E2E Household Renamed ${token}`;

    const member = await createTestContact(page.request, {
      firstname: `E2EHHMember${token}`,
      lastname: `Member${token}`,
    });
    const coMember = await createTestContact(page.request, {
      firstname: `E2EHHCo${token}`,
      lastname: `Co${token}`,
    });
    let householdId = '';

    try {
      // Create through the dialog; the POST response supplies the id used by
      // every API assertion below.
      await page.goto('/households');
      await waitForLoading(page);
      await page.getByRole('button', { name: 'Add Household', exact: true }).click();
      const createDialog = page.getByRole('dialog');
      await expect(createDialog).toContainText('Create Household');
      await createDialog.getByLabel('Name *').fill(name);
      const [createResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'POST' &&
            new URL(candidate.url()).pathname.endsWith('/api/v1/households'),
        ),
        createDialog.getByRole('button', { name: 'Save', exact: true }).click(),
      ]);
      expect(
        createResponse.ok(),
        `household create failed: ${createResponse.status()}`,
      ).toBeTruthy();
      householdId = (await createResponse.json()).household.id;
      await expect(page.getByText(name, { exact: true })).toBeVisible();

      let state = await getHousehold(page.request, householdId);
      expect(state.household.name).toBe(name);
      expect(state.household.type).toBe('family_unit');
      expect(state.members).toEqual([]);

      // Add both seeded contacts from the household card and verify the join
      // rows server-side rather than trusting the rows that just rendered.
      let addResponse = await addMemberThroughUi(page, name, member, householdId);
      expect(addResponse.ok(), `member add failed: ${addResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getHousehold(page.request, householdId)).members.map((m) => m.member_vcard_uid),
        )
        .toContain(member.uid);
      await expect(page.getByText('1 member', { exact: true })).toBeVisible();

      addResponse = await addMemberThroughUi(page, name, coMember, householdId);
      expect(addResponse.ok(), `co-member add failed: ${addResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getHousehold(page.request, householdId)).members.map((m) => m.member_vcard_uid),
        )
        .toContain(coMember.uid);
      state = await getHousehold(page.request, householdId);
      expect(state.members.map((m) => m.member_vcard_uid).sort()).toEqual(
        [member.uid, coMember.uid].sort(),
      );

      // The contact detail's "Lives at" block reflects the membership, the
      // member's own role and the co-member as a link to their contact page.
      await page.goto(`/contacts/${member.ID}`);
      await waitForLoading(page);
      await expect(page.getByRole('heading', { name: 'Lives at' })).toBeVisible();
      await expect(page.getByRole('link', { name, exact: true })).toBeVisible();
      await expect(page.getByText('Role: Adult', { exact: true })).toBeVisible();
      await expect(page.getByText(/Also here:/)).toBeVisible();
      await expect(
        page.getByRole('link', {
          name: `${coMember.firstname} ${coMember.lastname}`,
          exact: true,
        }),
      ).toHaveAttribute('href', `/contacts/${coMember.ID}`);

      // Rename and change the type in the edit dialog; the persisted row is the
      // oracle, and both members must survive the update.
      await page.goto('/households');
      await waitForLoading(page);
      await householdCard(page, name)
        .getByRole('button', { name: `Edit ${name}`, exact: true })
        .click();
      const editDialog = page.getByRole('dialog');
      await expect(editDialog).toContainText('Edit Household');
      await editDialog.getByLabel('Name *').fill(renamed);
      await editDialog.getByRole('combobox', { name: 'Type', exact: true }).click();
      await page.getByRole('option', { name: 'Roommates', exact: true }).click();
      const [renameResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'PUT' &&
            new URL(candidate.url()).pathname.endsWith(`/api/v1/households/${householdId}`),
        ),
        editDialog.getByRole('button', { name: 'Save', exact: true }).click(),
      ]);
      expect(
        renameResponse.ok(),
        `household rename failed: ${renameResponse.status()}`,
      ).toBeTruthy();
      await expect(page.getByText(renamed, { exact: true })).toBeVisible();
      state = await getHousehold(page.request, householdId);
      expect(state.household.name).toBe(renamed);
      expect(state.household.type).toBe('roommates');
      expect(state.members.map((m) => m.member_vcard_uid).sort()).toEqual(
        [member.uid, coMember.uid].sort(),
      );

      // Remove one member from the card; the API join row disappears and the
      // removed contact's detail page no longer renders "Lives at".
      const removeButton = householdCard(page, renamed).getByRole('button', {
        name: `Remove ${member.firstname} ${member.lastname} from household`,
        exact: true,
      });
      const [removeResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'DELETE' &&
            new URL(candidate.url()).pathname.endsWith(
              `/api/v1/households/${householdId}/members/${member.uid}`,
            ),
        ),
        removeButton.click(),
      ]);
      expect(removeResponse.ok(), `member remove failed: ${removeResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getHousehold(page.request, householdId)).members.map((m) => m.member_vcard_uid),
        )
        .not.toContain(member.uid);
      state = await getHousehold(page.request, householdId);
      expect(state.members.map((m) => m.member_vcard_uid)).toEqual([coMember.uid]);

      await page.goto(`/contacts/${member.ID}`);
      await waitForLoading(page);
      await expect(page.getByRole('heading', { name: 'Lives at' })).toHaveCount(0);

      // The remaining member still sees the household on their detail page.
      await page.goto(`/contacts/${coMember.ID}`);
      await waitForLoading(page);
      await expect(page.getByRole('link', { name: renamed, exact: true })).toBeVisible();

      // Delete through the card's native confirmation; the row and the
      // household are both gone, and the surviving contact loses the block.
      await page.goto('/households');
      await waitForLoading(page);
      let confirmMessage = '';
      page.once('dialog', async (dialog) => {
        confirmMessage = dialog.message();
        await dialog.accept();
      });
      const [deleteResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'DELETE' &&
            new URL(candidate.url()).pathname.endsWith(`/api/v1/households/${householdId}`),
        ),
        householdCard(page, renamed)
          .getByRole('button', { name: `Delete ${renamed}`, exact: true })
          .click(),
      ]);
      expect(
        deleteResponse.ok(),
        `household delete failed: ${deleteResponse.status()}`,
      ).toBeTruthy();
      expect(confirmMessage).toContain('Its members will not be deleted');
      await expect(page.getByText(renamed, { exact: true })).toHaveCount(0);
      await expect
        .poll(async () =>
          (await page.request.get(`${API_BASE_URL}/households/${householdId}`)).status(),
        )
        .toBe(404);

      await page.goto(`/contacts/${coMember.ID}`);
      await waitForLoading(page);
      await expect(page.getByRole('heading', { name: 'Lives at' })).toHaveCount(0);
      householdId = '';
    } finally {
      if (householdId) {
        await page.request.delete(`${API_BASE_URL}/households/${householdId}`).catch(() => {});
      }
      await deleteTestContact(page.request, member.ID);
      await deleteTestContact(page.request, coMember.ID);
    }
  });

  test('adding an existing member shows the error state and writes no duplicate row', async ({
    page,
  }) => {
    const token = uniqueToken();
    const name = `E2E Household Duplicate ${token}`;
    const contact = await createTestContact(page.request, {
      firstname: `E2EHHDupe${token}`,
      lastname: `Dupe${token}`,
    });

    const created = await page.request.post(`${API_BASE_URL}/households`, {
      data: { name, type: 'family_unit' },
    });
    expect(created.ok(), `failed to seed household: ${created.status()}`).toBeTruthy();
    const household: Household = (await created.json()).household;

    try {
      await page.goto('/households');
      await waitForLoading(page);
      const card = householdCard(page, name);
      await expect(card).toBeVisible();
      await card.getByRole('button', { name: 'Add Member', exact: true }).click();

      // Start the UI add, then insert the same member behind the page's back.
      // The stale autocomplete still offers the contact, so selecting it sends
      // a duplicate POST and the server rejects it with a 409.
      const search = card.getByPlaceholder(/Search contacts/);
      await search.fill(contact.lastname);
      const option = page.getByRole('option', {
        name: `${contact.firstname} ${contact.lastname}`,
        exact: true,
      });
      await expect(option).toBeVisible({ timeout: 15000 });
      await addMember(page.request, household.id, contact.uid);

      const [duplicateResponse] = await Promise.all([
        page.waitForResponse(
          (candidate) =>
            candidate.request().method() === 'POST' &&
            new URL(candidate.url()).pathname.endsWith(
              `/api/v1/households/${household.id}/members`,
            ),
        ),
        option.click(),
      ]);
      expect(duplicateResponse.status(), 'duplicate member add should be rejected').toBe(409);

      // The UI shows the server's error state (error toasts stay until
      // dismissed) and the API still holds exactly one membership row.
      await expect(
        page.getByRole('alert').filter({ hasText: 'Household membership already exists' }),
      ).toBeVisible();
      let state = await getHousehold(page.request, household.id);
      expect(state.members).toHaveLength(1);
      expect(state.members[0].member_vcard_uid).toBe(contact.uid);

      // A reload proves the persisted state is one member, not a duplicate.
      await page.reload();
      await waitForLoading(page);
      await expect(page.getByText('1 member', { exact: true })).toBeVisible();
      await expect(
        page.getByText(`${contact.firstname} ${contact.lastname}`, { exact: true }),
      ).toBeVisible();
      state = await getHousehold(page.request, household.id);
      expect(state.members).toHaveLength(1);
    } finally {
      await page.request.delete(`${API_BASE_URL}/households/${household.id}`).catch(() => {});
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
