import type { APIRequestContext, Page } from '@playwright/test';
import {
  type CreatedContact,
  createTestContact,
  deleteTestContact,
  expect,
  stableClick,
  test,
  uniqueToken,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #3516 (part of #3467): /activities was only ever opened by route
// sweeps, so no spec drove its real list/filter/search/create/edit/delete
// journeys against the running backend. This is the thin happy path plus one
// failure the issue asks for -- the lower layers own the matrix. Every UI
// action is followed by an assertion on the API state, and the automatic axe
// scan + page-error gate from fixtures.ts cover whatever the test leaves on
// screen.
test.describe('Activities page journey (#3516)', () => {
  interface ActivityContact {
    ID: number;
    firstname: string;
    lastname: string;
  }

  interface ActivityRow {
    ID: number;
    title: string;
    description?: string;
    location?: string;
    date: string;
    contacts?: ActivityContact[];
  }

  const day = (value: string) => value.slice(0, 10);
  const contactName = (contact: CreatedContact) => `${contact.firstname} ${contact.lastname}`;
  const contactIds = (activity: ActivityRow) =>
    (activity.contacts ?? []).map((contact) => contact.ID).sort((a, b) => a - b);

  async function createActivityViaApi(
    request: APIRequestContext,
    data: {
      title: string;
      description: string;
      location: string;
      date: string;
      contact_ids: number[];
    },
  ): Promise<ActivityRow> {
    const response = await request.post(`${API_BASE_URL}/activities`, { data });
    expect(
      response.ok(),
      `failed to seed activity: ${response.status()} ${await response.text()}`,
    ).toBeTruthy();
    const body = await response.json();
    return body.activity as ActivityRow;
  }

  async function getActivity(
    request: APIRequestContext,
    id: number,
  ): Promise<{ status: number; activity?: ActivityRow }> {
    const response = await request.get(`${API_BASE_URL}/activities/${id}`);
    if (response.status() === 404) return { status: 404 };
    expect(response.ok(), `failed to read activity ${id}: ${response.status()}`).toBeTruthy();
    return { status: response.status(), activity: (await response.json()) as ActivityRow };
  }

  async function listActivities(
    request: APIRequestContext,
    search: string,
  ): Promise<ActivityRow[]> {
    const response = await request.get(
      `${API_BASE_URL}/activities?limit=25&include=contacts&sort=date&search=${encodeURIComponent(
        search,
      )}`,
    );
    expect(response.ok(), `failed to list activities: ${response.status()}`).toBeTruthy();
    const body = await response.json();
    return (body.activities ?? []) as ActivityRow[];
  }

  async function activityIdsForContact(
    request: APIRequestContext,
    contactId: number,
  ): Promise<number[]> {
    const response = await request.get(`${API_BASE_URL}/contacts/${contactId}/activities`);
    expect(
      response.ok(),
      `failed to list a contact's activities: ${response.status()}`,
    ).toBeTruthy();
    const body = await response.json();
    return ((body.activities ?? []) as ActivityRow[]).map((activity) => activity.ID);
  }

  async function addContactToDialog(page: Page, contact: CreatedContact) {
    const dialog = page.getByRole('dialog');
    const picker = dialog.getByRole('combobox', { name: 'Contacts' });
    await picker.fill(contact.firstname);
    const option = page.getByRole('option', { name: contactName(contact), exact: true });
    await expect(option).toBeVisible();
    await option.click();
    await expect(dialog.getByText(contactName(contact), { exact: true })).toBeVisible();
  }

  test('lists, searches, filters, creates, edits and deletes a multi-contact activity', async ({
    page,
  }) => {
    const token = uniqueToken();
    const contacts: CreatedContact[] = [];
    let createdActivityId = 0;

    const seededMultiTitle = `E2E3516 seeded multi ${token}`;
    const seededOtherTitle = `E2E3516 seeded other ${token}`;
    const createdTitle = `E2E3516 created ${token}`;
    const editedTitle = `E2E3516 edited ${token}`;
    const editedDescription = `Edited through the activities page ${token}`;
    const editedLocation = `Edited hall ${token}`;

    try {
      // --- seed through the API: two contacts on one activity, a third for the edit ---
      const alice = await createTestContact(page.request, {
        firstname: `E2E3516A${token}`,
        lastname: 'Alpha',
      });
      contacts.push(alice);
      const bob = await createTestContact(page.request, {
        firstname: `E2E3516B${token}`,
        lastname: 'Beta',
      });
      contacts.push(bob);
      const carol = await createTestContact(page.request, {
        firstname: `E2E3516C${token}`,
        lastname: 'Gamma',
      });
      contacts.push(carol);

      const seededMulti = await createActivityViaApi(page.request, {
        title: seededMultiTitle,
        description: `Seeded multi-contact activity ${token}`,
        location: `Seed hall ${token}`,
        date: '2024-05-10T00:00:00Z',
        contact_ids: [alice.ID, bob.ID],
      });
      const seededOther = await createActivityViaApi(page.request, {
        title: seededOtherTitle,
        description: `Seeded other activity ${token}`,
        location: '',
        date: '2024-02-05T00:00:00Z',
        contact_ids: [],
      });
      expect(contactIds(seededMulti)).toEqual([alice.ID, bob.ID].sort((a, b) => a - b));
      expect(contactIds(seededOther)).toEqual([]);

      // --- list: both seeded rows and their contact links render ---
      await page.goto('/activities');
      const multiRow = page.getByText(seededMultiTitle, { exact: true });
      const otherRow = page.getByText(seededOtherTitle, { exact: true });
      await expect(multiRow).toBeVisible();
      await expect(otherRow).toBeVisible();
      await expect(page.getByRole('link', { name: contactName(alice), exact: true })).toBeVisible();
      await expect(page.getByRole('link', { name: contactName(bob), exact: true })).toBeVisible();

      // --- search: the title term narrows the list; clearing restores it ---
      const search = page.getByRole('textbox', { name: 'Search activities...', exact: true });
      await search.fill(seededMultiTitle);
      await expect(otherRow).toHaveCount(0);
      await expect(multiRow).toBeVisible();
      await search.fill('');
      await expect(otherRow).toBeVisible();

      // --- date filter (server-side): only the May activity survives Apr-May ---
      const fromField = page.getByRole('textbox', { name: 'From', exact: true });
      const toField = page.getByRole('textbox', { name: 'To', exact: true });
      await fromField.fill('2024-04-01');
      await fromField.press('Tab');
      await toField.fill('2024-05-31');
      await toField.press('Tab');
      await expect(otherRow).toHaveCount(0);
      await expect(multiRow).toBeVisible();

      await fromField.fill('');
      await fromField.press('Tab');
      await toField.fill('');
      await toField.press('Tab');
      await expect(otherRow).toBeVisible();

      // --- create through the UI with both seeded contacts ---
      await page.getByRole('button', { name: 'Add Activity' }).click();
      const addDialog = page.getByRole('dialog', { name: 'Add Activity' });
      await expect(addDialog).toBeVisible();
      await addDialog.getByLabel(/^Title/).fill(createdTitle);
      await addDialog.getByLabel(/^Description/).fill(`Created through the UI ${token}`);
      await addDialog.getByLabel(/^Location/).fill(`Creation hall ${token}`);
      await addDialog.getByLabel(/^Date\b/).fill('2024-07-04');
      await addContactToDialog(page, alice);
      await addContactToDialog(page, bob);

      const createResponse = page.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          new URL(response.url()).pathname === '/api/v1/activities',
      );
      await addDialog.getByRole('button', { name: 'Save', exact: true }).click();
      const createdResponse = await createResponse;
      expect(createdResponse.ok()).toBeTruthy();
      const createdBody = await createdResponse.json();
      createdActivityId = (createdBody.activity as ActivityRow).ID;
      await expect(addDialog).toBeHidden();
      await expect(page.getByText(createdTitle, { exact: true })).toBeVisible();

      const createdOnApi = await getActivity(page.request, createdActivityId);
      expect(createdOnApi.status).toBe(200);
      const createdActivity = createdOnApi.activity;
      if (!createdActivity) throw new Error('created activity was not returned by the API');
      expect(createdActivity.title).toBe(createdTitle);
      expect(day(createdActivity.date)).toBe('2024-07-04');
      expect(contactIds(createdActivity)).toEqual([alice.ID, bob.ID].sort((a, b) => a - b));
      expect((await listActivities(page.request, createdTitle)).map((a) => a.ID)).toEqual([
        createdActivityId,
      ]);
      expect(await activityIdsForContact(page.request, alice.ID)).toContain(createdActivityId);
      expect(await activityIdsForContact(page.request, bob.ID)).toContain(createdActivityId);

      // --- edit through the UI: fields and the contact set persist ---
      await stableClick(
        page.getByRole('button', { name: `Edit activity ${createdTitle}`, exact: true }),
      );
      const editDialog = page.getByRole('dialog', { name: 'Edit Activity' });
      await expect(editDialog).toBeVisible();
      await editDialog.getByLabel(/^Title/).fill(editedTitle);
      await editDialog.getByLabel(/^Description/).fill(editedDescription);
      await editDialog.getByLabel(/^Location/).fill(editedLocation);
      await editDialog.getByLabel(/^Date\b/).fill('2024-07-09');
      await addContactToDialog(page, carol);

      const updateResponse = page.waitForResponse(
        (response) =>
          response.request().method() === 'PUT' &&
          new URL(response.url()).pathname === `/api/v1/activities/${createdActivityId}`,
      );
      await editDialog.getByRole('button', { name: 'Save', exact: true }).click();
      expect((await updateResponse).ok()).toBeTruthy();
      await expect(editDialog).toBeHidden();
      await expect(page.getByText(editedTitle, { exact: true })).toBeVisible();
      await expect(page.getByText(createdTitle, { exact: true })).toHaveCount(0);

      const editedOnApi = await getActivity(page.request, createdActivityId);
      expect(editedOnApi.status).toBe(200);
      const editedActivity = editedOnApi.activity;
      if (!editedActivity) throw new Error('edited activity was not returned by the API');
      expect(editedActivity.title).toBe(editedTitle);
      expect(editedActivity.description).toBe(editedDescription);
      expect(editedActivity.location).toBe(editedLocation);
      expect(day(editedActivity.date)).toBe('2024-07-09');
      expect(contactIds(editedActivity)).toEqual(
        [alice.ID, bob.ID, carol.ID].sort((a, b) => a - b),
      );
      expect((await listActivities(page.request, editedTitle)).map((a) => a.ID)).toEqual([
        createdActivityId,
      ]);
      expect(await activityIdsForContact(page.request, carol.ID)).toContain(createdActivityId);

      // --- delete through the UI (the edit dialog's Delete + confirm) ---
      await stableClick(
        page.getByRole('button', { name: `Edit activity ${editedTitle}`, exact: true }),
      );
      await expect(editDialog).toBeVisible();
      page.once('dialog', (dialog) => {
        expect(dialog.message()).toBe('Are you sure you want to delete this item?');
        void dialog.accept();
      });
      await editDialog.getByRole('button', { name: 'Delete', exact: true }).click();
      await expect(editDialog).toBeHidden();
      await expect(page.getByText(editedTitle, { exact: true })).toHaveCount(0);

      await expect
        .poll(async () => (await getActivity(page.request, createdActivityId)).status)
        .toBe(404);
      expect(await listActivities(page.request, editedTitle)).toEqual([]);
      for (const contact of contacts) {
        expect(await activityIdsForContact(page.request, contact.ID)).not.toContain(
          createdActivityId,
        );
      }
    } finally {
      if (createdActivityId !== 0) {
        await page.request
          .delete(`${API_BASE_URL}/activities/${createdActivityId}`)
          .catch(() => {});
      }
      for (const contact of contacts) {
        await deleteTestContact(page.request, contact.ID);
      }
    }
  });

  test('a failed list load shows the retryable error state, not an empty log', async ({ page }) => {
    const token = uniqueToken();
    const contact = await createTestContact(page.request, {
      firstname: `E2E3516Fail${token}`,
      lastname: 'Failure',
    });
    const title = `E2E3516 failure ${token}`;
    let seededId = 0;

    try {
      const seeded = await createActivityViaApi(page.request, {
        title,
        description: `Seeded before the simulated outage ${token}`,
        location: '',
        date: '2024-09-12T00:00:00Z',
        contact_ids: [contact.ID],
      });
      seededId = seeded.ID;

      // Simulate one real backend failure in the browser only; the API seed
      // above is untouched, so the assertion below can prove nothing was lost.
      // Keep the matcher by reference so unroute() removes the same handler.
      const listMatcher = (url: URL) => url.pathname === '/api/v1/activities';
      await page.route(listMatcher, (route) =>
        route.request().method() === 'GET'
          ? route.fulfill({
              status: 503,
              contentType: 'application/json',
              body: JSON.stringify({
                error: { code: 'INTERNAL_ERROR', message: 'Service unavailable' },
                request_id: 'req-e2e-3516',
                timestamp: '2026-12-09T00:00:00Z',
              }),
            })
          : route.fallback(),
      );

      await page.goto('/activities');
      const alert = page
        .getByRole('alert')
        .filter({ hasText: /couldn.t load this data/i })
        .first();
      await expect(alert).toBeVisible();
      await expect(alert).toContainText(/service unavailable/i);
      await expect(alert.getByRole('button', { name: 'Retry' })).toBeVisible();
      await expect(page.getByTestId('activities-empty')).toHaveCount(0);
      expect((await getActivity(page.request, seededId)).activity?.title).toBe(title);

      // Retry goes to the real (still healthy) backend and renders the row.
      await page.unroute(listMatcher);
      await alert.getByRole('button', { name: 'Retry' }).click();
      await expect(alert).toBeHidden();
      await expect(page.getByText(title, { exact: true })).toBeVisible();
      expect((await listActivities(page.request, title)).map((a) => a.ID)).toEqual([seededId]);
    } finally {
      if (seededId !== 0) {
        await page.request.delete(`${API_BASE_URL}/activities/${seededId}`).catch(() => {});
      }
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
