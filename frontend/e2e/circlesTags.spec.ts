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

// Issue #3517 / parent #3467 item 4: circles and tags had backend deep tests
// and component tests but no Playwright journey driving the shipped bundle
// against the real server. This spec owns the management page
// (/circles, /circles?tab=tags) plus the contact-side membership controls, and
// asserts the API after every mutation so a UI that only updates local state
// cannot pass. The automatic per-test axe scan and page-error gate in
// fixtures.ts cover both pages and their confirm/dialog states.

interface Circle {
  id: string;
  name: string;
}

interface CircleMember {
  circle_id: string;
  member_vcard_uid: string;
}

interface Tag {
  id: string;
  name: string;
}

interface ContactTag {
  tag_id: string;
  contact_vcard_uid: string;
}

async function getCircle(
  request: APIRequestContext,
  id: string,
): Promise<{ circle: Circle; members: CircleMember[] }> {
  const response = await request.get(`${API_BASE_URL}/circles/${id}`);
  expect(response.ok(), `failed to read circle ${id}: ${response.status()}`).toBeTruthy();
  return response.json();
}

async function getTag(
  request: APIRequestContext,
  id: string,
): Promise<{ tag: Tag; contacts: ContactTag[] }> {
  const response = await request.get(`${API_BASE_URL}/tags/${id}`);
  expect(response.ok(), `failed to read tag ${id}: ${response.status()}`).toBeTruthy();
  return response.json();
}

/** Picks an existing circle/tag from the contact-header autocomplete. */
async function assignFromContactHeader(
  page: Page,
  section: 'Circles' | 'Tags',
  option: string,
): Promise<void> {
  await page.getByRole('button', { name: 'Edit', exact: true, description: section }).click();
  const combo = page.getByRole('combobox', {
    name: section === 'Circles' ? 'Select existing circle...' : 'Select tag...',
  });
  await combo.click();
  await page.getByRole('option', { name: option, exact: true }).click();
}

test.describe('Circles and tags', () => {
  test('create a circle, add and remove a member, rename it, and filter contacts by it', async ({
    page,
  }) => {
    const token = uniqueToken();
    const circleName = `E2E Circle ${token}`;
    const renamedCircle = `E2E Circle Renamed ${token}`;

    const member = await createTestContact(page.request, { lastname: `Member ${token}` });
    const outsider = await createTestContact(page.request, { lastname: `Outsider ${token}` });
    let circleId: string | undefined;

    try {
      // Create the circle through the management UI; seed the contacts via the
      // API above. The POST response supplies the id for the API assertions.
      await page.goto('/circles');
      await waitForLoading(page);
      await page.getByPlaceholder(/New circle name/).fill(circleName);
      const [createResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            new URL(response.url()).pathname.endsWith('/api/v1/circles'),
        ),
        page.getByRole('button', { name: 'Add', exact: true }).click(),
      ]);
      expect(createResponse.ok(), `circle create failed: ${createResponse.status()}`).toBeTruthy();
      circleId = (await createResponse.json()).circle.id;
      await expect(page.getByRole('listitem').filter({ hasText: circleName })).toBeVisible();

      let state = await getCircle(page.request, circleId);
      expect(state.circle.name).toBe(circleName);
      expect(state.members).toEqual([]);

      // Assign the member from the contact page, then verify the join row on
      // the API rather than trusting the chip that just rendered.
      await page.goto(`/contacts/${member.ID}`);
      await waitForLoading(page);
      const [assignResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/circles/${circleId}/members`),
        ),
        assignFromContactHeader(page, 'Circles', circleName),
      ]);
      expect(assignResponse.ok(), `member add failed: ${assignResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getCircle(page.request, circleId!)).members.map((m) => m.member_vcard_uid),
        )
        .toContain(member.uid);
      await expect(page.locator('.MuiChip-root').filter({ hasText: circleName })).toBeVisible();

      // The contact list shows the membership chip and its circle filter
      // narrows the list to this circle's members only.
      await page.goto(
        `/contacts?search=${encodeURIComponent(member.firstname)}&has_contact_info=false`,
      );
      await waitForLoading(page);
      const memberCard = page.locator(`[data-contact-id="${member.ID}"]`);
      const outsiderCard = page.locator(`[data-contact-id="${outsider.ID}"]`);
      await expect(memberCard).toBeVisible();
      await expect(memberCard.getByText(circleName, { exact: true })).toBeVisible();

      await page.getByRole('combobox', { name: 'Filter by Circle' }).click();
      await page.getByRole('option', { name: circleName, exact: true }).click();
      await expect(memberCard).toBeVisible();
      await expect(outsiderCard).toHaveCount(0);

      // Rename through the management list; the persisted name is the oracle.
      await page.goto('/circles');
      await waitForLoading(page);
      let row = page.getByRole('listitem').filter({ hasText: circleName });
      await row.getByRole('button', { name: `Edit ${circleName}`, exact: true }).click();
      // Once editing starts the row no longer contains the name as text (it is
      // the textbox's value), so re-locate the row by its edit control.
      const editingRow = page.getByRole('listitem').filter({ has: page.getByRole('textbox') });
      await editingRow.getByRole('textbox').fill(renamedCircle);
      const [renameResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'PUT' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/circles/${circleId}`),
        ),
        editingRow.getByRole('button', { name: 'Save', exact: true }).click(),
      ]);
      expect(renameResponse.ok(), `circle rename failed: ${renameResponse.status()}`).toBeTruthy();
      await expect(page.getByRole('listitem').filter({ hasText: renamedCircle })).toBeVisible();
      state = await getCircle(page.request, circleId);
      expect(state.circle.name).toBe(renamedCircle);
      expect(state.members.map((m) => m.member_vcard_uid)).toContain(member.uid);

      // Remove the member from the contact header and verify the join row is
      // gone from the API.
      await page.goto(`/contacts/${member.ID}`);
      await waitForLoading(page);
      await page.getByRole('button', { name: 'Edit', exact: true, description: 'Circles' }).click();
      const chip = page.locator('.MuiChip-root').filter({ hasText: renamedCircle });
      const [removeResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'DELETE' &&
            new URL(response.url()).pathname.endsWith(
              `/api/v1/circles/${circleId}/members/${member.uid}`,
            ),
        ),
        chip.locator('.MuiChip-deleteIcon').click(),
      ]);
      expect(removeResponse.ok(), `member remove failed: ${removeResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getCircle(page.request, circleId!)).members.map((m) => m.member_vcard_uid),
        )
        .not.toContain(member.uid);

      // Delete through the management list, accepting the native confirm. The
      // circle is gone from the API and the member's contact page.
      await page.goto('/circles');
      await waitForLoading(page);
      row = page.getByRole('listitem').filter({ hasText: renamedCircle });
      let confirmMessage = '';
      page.once('dialog', async (dialog) => {
        confirmMessage = dialog.message();
        await dialog.accept();
      });
      const [deleteResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'DELETE' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/circles/${circleId}`),
        ),
        row.getByRole('button', { name: `Delete ${renamedCircle}`, exact: true }).click(),
      ]);
      expect(deleteResponse.ok(), `circle delete failed: ${deleteResponse.status()}`).toBeTruthy();
      expect(confirmMessage).toContain(renamedCircle);
      await expect(page.getByRole('listitem').filter({ hasText: renamedCircle })).toHaveCount(0);
      await expect
        .poll(async () => (await page.request.get(`${API_BASE_URL}/circles/${circleId}`)).status())
        .toBe(404);
      circleId = undefined;
    } finally {
      if (circleId) {
        await page.request.delete(`${API_BASE_URL}/circles/${circleId}`).catch(() => {});
      }
      await deleteTestContact(page.request, member.ID);
      await deleteTestContact(page.request, outsider.ID);
    }
  });

  test('create a tag, assign and remove it, rename it, and show it on the contact list', async ({
    page,
  }) => {
    const token = uniqueToken();
    const tagName = `E2E Tag ${token}`;
    const renamedTag = `E2E Tag Renamed ${token}`;
    const contact = await createTestContact(page.request, { lastname: `Tagged ${token}` });
    let tagId: string | undefined;

    try {
      await page.goto('/circles?tab=tags');
      await waitForLoading(page);
      await page.getByPlaceholder(/New tag name/).fill(tagName);
      const [createResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            new URL(response.url()).pathname.endsWith('/api/v1/tags'),
        ),
        page.getByRole('button', { name: 'Add', exact: true }).click(),
      ]);
      expect(createResponse.ok(), `tag create failed: ${createResponse.status()}`).toBeTruthy();
      tagId = (await createResponse.json()).tag.id;
      await expect(page.getByRole('listitem').filter({ hasText: tagName })).toBeVisible();

      let state = await getTag(page.request, tagId);
      expect(state.tag.name).toBe(tagName);
      expect(state.contacts).toEqual([]);

      // Assign from the contact page and assert the join row.
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);
      const [assignResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/tags/${tagId}/contacts`),
        ),
        assignFromContactHeader(page, 'Tags', tagName),
      ]);
      expect(assignResponse.ok(), `tag assign failed: ${assignResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getTag(page.request, tagId!)).contacts.map((c) => c.contact_vcard_uid),
        )
        .toContain(contact.uid);
      await expect(page.locator('.MuiChip-root').filter({ hasText: tagName })).toBeVisible();

      // Rename through the tags tab.
      await page.goto('/circles?tab=tags');
      await waitForLoading(page);
      const row = page.getByRole('listitem').filter({ hasText: tagName });
      await row.getByRole('button', { name: `Edit ${tagName}`, exact: true }).click();
      const editingRow = page.getByRole('listitem').filter({ has: page.getByRole('textbox') });
      await editingRow.getByRole('textbox').fill(renamedTag);
      const [renameResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'PUT' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/tags/${tagId}`),
        ),
        editingRow.getByRole('button', { name: 'Save', exact: true }).click(),
      ]);
      expect(renameResponse.ok(), `tag rename failed: ${renameResponse.status()}`).toBeTruthy();
      await expect(page.getByRole('listitem').filter({ hasText: renamedTag })).toBeVisible();
      state = await getTag(page.request, tagId);
      expect(state.tag.name).toBe(renamedTag);
      expect(state.contacts.map((c) => c.contact_vcard_uid)).toContain(contact.uid);

      // The renamed tag appears on the contacts list card.
      await page.goto(
        `/contacts?search=${encodeURIComponent(contact.firstname)}&has_contact_info=false`,
      );
      await waitForLoading(page);
      const card = page.locator(`[data-contact-id="${contact.ID}"]`);
      await expect(card).toBeVisible();
      await expect(card.getByText(renamedTag, { exact: true })).toBeVisible();

      // Remove the tag from the contact header.
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);
      await page.getByRole('button', { name: 'Edit', exact: true, description: 'Tags' }).click();
      const chip = page.locator('.MuiChip-root').filter({ hasText: renamedTag });
      const [removeResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'DELETE' &&
            new URL(response.url()).pathname.endsWith(
              `/api/v1/tags/${tagId}/contacts/${contact.uid}`,
            ),
        ),
        chip.locator('.MuiChip-deleteIcon').click(),
      ]);
      expect(removeResponse.ok(), `tag remove failed: ${removeResponse.status()}`).toBeTruthy();
      await expect
        .poll(async () =>
          (await getTag(page.request, tagId!)).contacts.map((c) => c.contact_vcard_uid),
        )
        .not.toContain(contact.uid);

      // Delete the tag and verify it is gone.
      await page.goto('/circles?tab=tags');
      await waitForLoading(page);
      const deleteRow = page.getByRole('listitem').filter({ hasText: renamedTag });
      let confirmMessage = '';
      page.once('dialog', async (dialog) => {
        confirmMessage = dialog.message();
        await dialog.accept();
      });
      const [deleteResponse] = await Promise.all([
        page.waitForResponse(
          (response) =>
            response.request().method() === 'DELETE' &&
            new URL(response.url()).pathname.endsWith(`/api/v1/tags/${tagId}`),
        ),
        deleteRow.getByRole('button', { name: `Delete ${renamedTag}`, exact: true }).click(),
      ]);
      expect(deleteResponse.ok(), `tag delete failed: ${deleteResponse.status()}`).toBeTruthy();
      expect(confirmMessage).toContain(renamedTag);
      await expect(page.getByRole('listitem').filter({ hasText: renamedTag })).toHaveCount(0);
      await expect
        .poll(async () => (await page.request.get(`${API_BASE_URL}/tags/${tagId}`)).status())
        .toBe(404);
      tagId = undefined;
    } finally {
      if (tagId) {
        await page.request.delete(`${API_BASE_URL}/tags/${tagId}`).catch(() => {});
      }
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('a duplicate circle name shows the inline error and writes nothing', async ({ page }) => {
    const name = `E2E Duplicate Circle ${uniqueToken()}`;
    const created = await page.request.post(`${API_BASE_URL}/circles`, { data: { name } });
    expect(created.ok(), `failed to seed circle: ${created.status()}`).toBeTruthy();
    const circle: Circle = (await created.json()).circle;

    try {
      await page.goto('/circles');
      await waitForLoading(page);
      await expect(page.getByRole('listitem').filter({ hasText: name })).toHaveCount(1);

      // The 409 is reported inline under the add field (issue #2362), not as a
      // toast, and no second row appears locally.
      await page.getByPlaceholder(/New circle name/).fill(name);
      await page.getByRole('button', { name: 'Add', exact: true }).click();
      await expect(page.getByText('A circle with this name already exists')).toBeVisible();
      await expect(page.getByRole('listitem').filter({ hasText: name })).toHaveCount(1);

      // The API still holds exactly the seeded circle, with its original id.
      const listResponse = await page.request.get(`${API_BASE_URL}/circles?limit=200`);
      expect(listResponse.ok()).toBeTruthy();
      const list = (await listResponse.json()).circles as Circle[];
      const sameName = list.filter((c) => c.name.toLowerCase() === name.toLowerCase());
      expect(sameName.map((c) => c.id)).toEqual([circle.id]);
    } finally {
      await page.request.delete(`${API_BASE_URL}/circles/${circle.id}`).catch(() => {});
    }
  });
});
