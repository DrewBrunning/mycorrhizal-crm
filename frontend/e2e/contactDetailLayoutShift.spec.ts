import { createTestContact, deleteTestContact, expect, test, waitForLoading } from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #3455: ConnectionsPanel defers its fetch behind an IntersectionObserver
// and used to render nothing, then a spinner, then its result -- so everything
// below it (the Add Note button) moved 15-20 ms after a click's mousedown.
// `stableClick` hid that in the specs; this spec pins the layout itself.
//
// Run against the plain `page.click`-free path on purpose: no stableClick, no
// retry around the measurement.

declare global {
  interface Window {
    __cls: number;
  }
}

test.describe('Contact detail layout stability', () => {
  test('connections loading does not move the controls below it', async ({
    page,
    request,
    browserName,
  }) => {
    const contact = await createTestContact(request, { lastname: 'ShiftA' });
    const other = await createTestContact(request, { lastname: 'ShiftB' });
    try {
      const edge = await request.post(`${API_BASE_URL}/relationship-edges`, {
        data: { source_id: contact.uid, target_id: other.uid, type: 'sibling_of' },
      });
      expect(edge.ok(), `seed relationship: ${edge.status()} ${await edge.text()}`).toBeTruthy();

      // layout-shift entries exist in Chromium only; the bounding-box check
      // below runs on every browser.
      await page.addInitScript(() => {
        window.__cls = 0;
        try {
          new PerformanceObserver((list) => {
            for (const entry of list.getEntries()) {
              const shift = entry as PerformanceEntry & {
                value: number;
                hadRecentInput: boolean;
              };
              if (!shift.hadRecentInput) window.__cls += shift.value;
            }
          }).observe({ type: 'layout-shift', buffered: true });
        } catch {
          // unsupported entry type (Firefox/WebKit)
        }
      });

      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      // Scrolling the timeline into view brings the panel inside its
      // IntersectionObserver rootMargin, which is what starts its fetch.
      const addNote = page.getByRole('button', { name: /add note/i });
      await addNote.scrollIntoViewIfNeeded();
      const before = await addNote.boundingBox();
      await page.waitForTimeout(1000);
      const after = await addNote.boundingBox();

      expect(before).not.toBeNull();
      expect(after).toEqual(before);
      // The connection actually rendered, so the fetch did land in the window.
      await expect(page.getByTestId('connections-results')).toContainText(other.firstname);

      if (browserName === 'chromium') {
        const cls = await page.evaluate(() => window.__cls);
        expect(cls).toBeLessThan(0.1);
      }
    } finally {
      await deleteTestContact(request, other.ID);
      await deleteTestContact(request, contact.ID);
    }
  });
});
