import type { APIRequestContext, Page } from '@playwright/test';
import {
  createTestContact,
  deleteTestContact,
  expect,
  test,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, E2E_CONTACT_PREFIX } from './global-setup';

/**
 * Notes page journey (issue #3515, part of #3467).
 *
 * The page was only ever opened by axe/route sweeps: no spec drove its real
 * controls against the real backend, so list rendering, the search/scope/date
 * filters, the edit dialog and the delete path could regress without a failure.
 *
 * The one happy path seeds notes through the API (two unfiled plus one filed
 * under a contact), then filters, edits, creates and deletes through the UI.
 * After every action it re-reads the API, so a UI that only updates optimistic
 * state is not enough. The one failure case stubs only the notes list request
 * to prove the shared LoadError appears and that recovering with Retry leaves
 * the server-side note intact.
 *
 * Importing `test` (not `authTest`) opts into the automatic per-test axe scan
 * and the uncaught-page-error gate in fixtures.ts.
 */

interface SeededNote {
  ID: number;
  content: string;
  date: string;
}

async function seedNote(
  request: APIRequestContext,
  input: { content: string; date: string; contactId?: number },
): Promise<SeededNote> {
  const path =
    input.contactId == null
      ? `${API_BASE_URL}/notes`
      : `${API_BASE_URL}/contacts/${input.contactId}/notes`;
  const response = await request.post(path, {
    data:
      input.contactId == null
        ? { content: input.content, date: input.date, contact_id: null }
        : { content: input.content, date: input.date },
  });
  expect(response.ok(), `failed to seed note: ${response.status()}`).toBeTruthy();
  const body = await response.json();
  return body.note;
}

/** Deletes a seeded note through the API, tolerating one the UI already removed. */
async function deleteNoteQuietly(request: APIRequestContext, id: number): Promise<void> {
  await request.delete(`${API_BASE_URL}/notes/${id}`).catch(() => {});
}

async function listNotes(
  request: APIRequestContext,
  query: Record<string, string>,
): Promise<Array<{ ID: number; content: string; contact_id: number | null }>> {
  const params = new URLSearchParams({ limit: '50', sort: 'date', ...query });
  const response = await request.get(`${API_BASE_URL}/notes?${params.toString()}`);
  expect(response.ok(), `failed to list notes: ${response.status()}`).toBeTruthy();
  const body = await response.json();
  return body.notes;
}

/**
 * Types an exact day into a DateField. DateField's parser accepts ISO dates
 * regardless of the user's display preference, so this does not depend on the
 * account's date_format (the default is DD.MM.YYYY).
 */
async function pickDate(page: Page, label: string, iso: string) {
  const field = page.getByRole('textbox', { name: label });
  await field.fill(iso);
  await field.press('Enter');
}

test.describe('Notes page', () => {
  test('filters, edits, creates and deletes notes, with the API reflecting each action', async ({
    page,
  }) => {
    const token = uniqueToken();
    const contact = await createTestContact(page.request, {
      firstname: `${E2E_CONTACT_PREFIX}NotesPage`,
      lastname: 'Subject',
    });

    const alphaText = `Notes alpha-${token}`;
    const bravoText = `Notes bravo-${token}`;
    const contactText = `Notes contact-${token}`;
    const createdText = `Notes created-${token}`;
    const editedText = `Notes alpha-edited-${token}`;

    const seeded: SeededNote[] = [];
    let createdId: number | null = null;

    try {
      seeded.push(
        await seedNote(page.request, {
          content: alphaText,
          date: '2026-01-10T12:00:00Z',
        }),
        await seedNote(page.request, {
          content: bravoText,
          date: '2026-02-15T12:00:00Z',
        }),
        await seedNote(page.request, {
          content: contactText,
          date: '2026-03-20T12:00:00Z',
          contactId: contact.ID,
        }),
      );
      const [alpha, bravo, contactNote] = seeded;

      await page.goto('/notes');
      await waitForLoading(page);

      // The default "All notes" view lists filed and unfiled notes, and the
      // filed one carries a link to its contact.
      await expect(page.getByText(alphaText)).toBeVisible();
      await expect(page.getByText(bravoText)).toBeVisible();
      await expect(page.getByText(contactText)).toBeVisible();
      await expect(
        page.getByRole('link', { name: `${contact.firstname} ${contact.lastname}` }),
      ).toBeVisible();

      // --- Search filter -------------------------------------------------
      const search = page.getByRole('textbox', { name: 'Search...' });
      await search.fill(`alpha-${token}`);
      await expect(page.getByText(alphaText)).toBeVisible();
      await expect(page.getByText(bravoText)).toHaveCount(0);
      await expect(page.getByText(contactText)).toHaveCount(0);

      const searched = await listNotes(page.request, {
        search: `alpha-${token}`,
        scope: 'all',
        include: 'contacts',
      });
      expect(searched.map((note) => note.ID)).toEqual([alpha.ID]);

      await search.fill('');
      await expect(page.getByText(bravoText)).toBeVisible();

      // --- Scope filter --------------------------------------------------
      await page.getByRole('button', { name: 'Unfiled' }).click();
      await expect(page.getByText(alphaText)).toBeVisible();
      await expect(page.getByText(bravoText)).toBeVisible();
      await expect(page.getByText(contactText)).toHaveCount(0);

      const unfiled = await listNotes(page.request, { scope: 'unfiled' });
      const unfiledIds = unfiled.map((note) => note.ID);
      expect(unfiledIds).toContain(alpha.ID);
      expect(unfiledIds).toContain(bravo.ID);
      expect(unfiledIds).not.toContain(contactNote.ID);

      await page.getByRole('button', { name: 'All notes' }).click();
      await expect(page.getByText(contactText)).toBeVisible();

      // --- Date filter ---------------------------------------------------
      await pickDate(page, 'From', '2026-02-01');
      await pickDate(page, 'To', '2026-02-28');
      await expect(page.getByText(bravoText)).toBeVisible();
      await expect(page.getByText(alphaText)).toHaveCount(0);
      await expect(page.getByText(contactText)).toHaveCount(0);

      const inRange = await listNotes(page.request, {
        fromDate: '2026-02-01',
        toDate: '2026-02-28',
        scope: 'all',
      });
      expect(inRange.map((note) => note.ID)).toEqual([bravo.ID]);

      await page.getByRole('textbox', { name: 'From' }).fill('');
      await page.getByRole('textbox', { name: 'To' }).fill('');
      await expect(page.getByText(alphaText)).toBeVisible();

      // --- Edit ----------------------------------------------------------
      await page.getByRole('button', { name: `Edit note ${alphaText}` }).click();
      const editDialog = page.getByRole('dialog');
      await expect(editDialog.getByRole('heading', { name: 'Edit Note' })).toBeVisible();
      await editDialog.getByLabel('Content').fill(editedText);
      await editDialog.getByRole('button', { name: 'Save' }).click();
      await expect(editDialog).toBeHidden();

      await expect(page.getByText(editedText)).toBeVisible();
      await expect(page.getByText(alphaText)).toHaveCount(0);

      const editedResponse = await page.request.get(`${API_BASE_URL}/notes/${alpha.ID}`);
      expect(editedResponse.ok(), `GET note failed: ${editedResponse.status()}`).toBeTruthy();
      const editedNote = await editedResponse.json();
      expect(editedNote.content).toBe(editedText);
      const editedList = await listNotes(page.request, {
        search: `alpha-edited-${token}`,
        scope: 'all',
      });
      expect(editedList.map((note) => note.ID)).toEqual([alpha.ID]);

      // --- Create --------------------------------------------------------
      await page.getByRole('button', { name: 'Add Note' }).click();
      const addDialog = page.getByRole('dialog');
      await expect(addDialog.getByRole('heading', { name: 'Add Note' })).toBeVisible();
      // The required field's accessible label carries MUI's " *" suffix.
      await addDialog.getByLabel('Content *').fill(createdText);
      await addDialog.getByRole('button', { name: 'Save' }).click();
      await expect(addDialog).toBeHidden();

      await expect(page.getByText(createdText)).toBeVisible();
      const createdList = await listNotes(page.request, {
        search: `created-${token}`,
        scope: 'all',
      });
      expect(createdList).toHaveLength(1);
      expect(createdList[0].content).toBe(createdText);
      expect(createdList[0].contact_id).toBeNull();
      createdId = createdList[0].ID;

      // --- Delete --------------------------------------------------------
      await page.getByRole('button', { name: `Edit note ${bravoText}` }).click();
      const deleteDialog = page.getByRole('dialog');
      await expect(deleteDialog.getByRole('heading', { name: 'Edit Note' })).toBeVisible();
      // The dialog confirms through window.confirm before it calls the API.
      page.once('dialog', (dialog) => void dialog.accept());
      await deleteDialog.getByRole('button', { name: 'Delete' }).click();
      await expect(deleteDialog).toBeHidden();

      await expect(page.getByText(bravoText)).toHaveCount(0);
      const deletedResponse = await page.request.get(`${API_BASE_URL}/notes/${bravo.ID}`);
      expect(deletedResponse.status()).toBe(404);
      const afterDelete = await listNotes(page.request, {
        search: `bravo-${token}`,
        scope: 'all',
      });
      expect(afterDelete).toHaveLength(0);

      // The filed note was never touched by any of the above.
      const stillFiled = await listNotes(page.request, {
        search: `contact-${token}`,
        scope: 'all',
        include: 'contacts',
      });
      expect(stillFiled).toHaveLength(1);
      expect(stillFiled[0].ID).toBe(contactNote.ID);
    } finally {
      for (const note of seeded) await deleteNoteQuietly(page.request, note.ID);
      if (createdId != null) await deleteNoteQuietly(page.request, createdId);
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('a failed notes load shows the error state, and Retry recovers without losing the note', async ({
    page,
  }) => {
    const token = uniqueToken();
    const noteText = `Notes failure-${token}`;
    const note = await seedNote(page.request, {
      content: noteText,
      date: '2026-04-01T12:00:00Z',
    });

    try {
      // Fail only the notes list request; auth, config and every other API
      // call still reach the real backend, so the shell boots normally.
      await page.route(
        (url) => url.pathname === '/api/v1/notes',
        (route) => {
          if (route.request().method() !== 'GET') return route.fallback();
          return route.fulfill({
            status: 500,
            contentType: 'application/json',
            body: JSON.stringify({
              error: { code: 'INTERNAL_ERROR', message: 'Simulated notes outage' },
              request_id: 'req-e2e-3515',
              timestamp: '2026-12-09T00:00:00Z',
            }),
          });
        },
      );

      await page.goto('/notes');
      const alert = page.getByRole('alert').filter({ hasText: /couldn.t load this data/i });
      await expect(alert).toBeVisible();
      await expect(alert).toContainText('req-e2e-3515');
      // The failed load must not masquerade as an empty notebook.
      await expect(page.getByText(noteText)).toHaveCount(0);

      // The outage was only in the browser: the note is still on the server.
      const beforeRetry = await listNotes(page.request, {
        search: `failure-${token}`,
        scope: 'all',
      });
      expect(beforeRetry.map((item) => item.ID)).toEqual([note.ID]);

      await page.unrouteAll({ behavior: 'ignoreErrors' });
      await alert.getByRole('button', { name: 'Retry' }).click();
      await expect(alert).toBeHidden();
      await expect(page.getByText(noteText)).toBeVisible();
    } finally {
      await deleteNoteQuietly(page.request, note.ID);
    }
  });
});
