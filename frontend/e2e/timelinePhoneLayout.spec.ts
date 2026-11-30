import type { Page } from '@playwright/test';
import { createTestContact, deleteTestContact, expect, test } from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #1783: the timeline (the /activities page and the contact page's
// Timeline section) reserved a fixed share of the width for the date column
// and dot rail, leaving ~90px for the card at phone widths -- crushed titles
// and a horizontal page scroll (45px at 320px). Below `sm` it is a single
// column now. These specs pin: no horizontal page overflow at 320/360, the
// card is wide enough to read, titles wrap between words, and a missing
// description renders nothing (no "No description" placeholder).
const LONG_WORD = 'veryveryveryverylongunbrokenwordthatshouldwrapproperlyinsidethecard';

async function expectNoHorizontalOverflow(page: Page): Promise<void> {
  const { scrollWidth, clientWidth } = await page.evaluate(() => ({
    scrollWidth: document.documentElement.scrollWidth,
    clientWidth: document.documentElement.clientWidth,
  }));
  expect(scrollWidth, 'the page must not scroll horizontally').toBeLessThanOrEqual(clientWidth);
}

async function seedActivities(page: Page, contactId: number): Promise<void> {
  const rows = [
    { title: "Cousins' reunion", description: '' },
    { title: 'Standup with Soren', description: `Weekly sync ${LONG_WORD}` },
  ];
  for (const row of rows) {
    const response = await page.request.post(`${API_BASE_URL}/activities`, {
      data: { ...row, date: new Date().toISOString(), contact_ids: [contactId] },
    });
    expect(response.ok(), `activity: ${await response.text()}`).toBeTruthy();
  }
}

for (const width of [320, 360]) {
  test.describe(`Timeline phone layout at ${width}px (#1783)`, () => {
    test.use({ viewport: { width, height: 740 } });

    test('/activities and the contact timeline do not scroll horizontally and cards stay readable', async ({
      page,
    }) => {
      const contact = await createTestContact(page.request, {
        firstname: 'Timeline',
        lastname: 'Phone',
      });
      try {
        await seedActivities(page, contact.ID);

        for (const route of ['/activities', `/contacts/${contact.ID}`]) {
          await page.goto(route);
          const title = page.getByText("Cousins' reunion").first();
          await expect(title).toBeVisible();

          await expectNoHorizontalOverflow(page);

          // The card is no longer crushed to ~90px by the date column + rail (the
          // contact page nests the timeline in padded panels, ~192px at 320).
          const card = page.locator('.MuiTimelineContent-root .MuiPaper-root').first();
          const box = await card.boundingBox();
          expect(box?.width ?? 0, `${route} card width`).toBeGreaterThan(150);

          // The title wraps between words, never mid-word. #1783's requirement
          // is a readable card, not that every title is exactly one line:
          // asserting a one-line height made this fail by 2px at 320px once the
          // outlined card border (#3047) shrank the content box (#3068), and
          // any engine font-metric shift can flip it again. Check the property
          // that matters instead: the column is at least as wide as the
          // title's longest word (so a wrap can only land on a space), the
          // title does not overflow its box, and it renders at least one line.
          const titleMetrics = await title.evaluate((el) => {
            const style = getComputedStyle(el);
            const words = (el.textContent ?? '').trim().split(/\s+/);
            const ctx = document.createElement('canvas').getContext('2d');
            if (!ctx) throw new Error('2d canvas unavailable');
            ctx.font = `${style.fontWeight} ${style.fontSize} ${style.fontFamily}`;
            const widestWord = Math.max(...words.map((word) => ctx.measureText(word).width));
            const rect = el.getBoundingClientRect();
            return {
              width: rect.width,
              height: rect.height,
              lineHeight: Number.parseFloat(style.lineHeight),
              widestWord,
              overflowsHorizontally: el.scrollWidth > el.clientWidth + 1,
            };
          });
          expect(
            titleMetrics.overflowsHorizontally,
            `${route} title does not overflow its box`,
          ).toBe(false);
          expect(
            titleMetrics.widestWord,
            `${route} title column fits its longest word, so it wraps between words`,
          ).toBeLessThanOrEqual(titleMetrics.width + 1);
          expect(
            titleMetrics.height,
            `${route} title renders at least one line`,
          ).toBeGreaterThanOrEqual(titleMetrics.lineHeight - 1);

          // No "No description" placeholder for an activity without one.
          await expect(page.getByText('No description')).toHaveCount(0);

          // A long unbroken word in a description wraps inside its card instead
          // of overflowing it (`overflowWrap: anywhere` on the /activities
          // description). This is card-local, so it still holds if an ancestor
          // ever clips overflow and hides it from the page-level check above
          // (hand-verified: with the page check disabled and overflowWrap
          // reverted, this assertion fails on /activities).
          const longText = page.getByText(LONG_WORD, { exact: false }).first();
          await expect(longText).toBeVisible();
          const longCard = page
            .locator('.MuiTimelineContent-root .MuiPaper-root')
            .filter({ has: longText })
            .first();
          const cardOverflows = await longCard.evaluate(
            (el) => el.scrollWidth > el.clientWidth + 1,
          );
          expect(cardOverflows, `${route} card content does not overflow the card`).toBe(false);
        }
      } finally {
        await deleteTestContact(page.request, contact.ID);
      }
    });
  });
}
