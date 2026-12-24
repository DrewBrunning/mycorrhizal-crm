import type { Locator, Page } from '@playwright/test';

/** The post-sign-in passkey offer dialog (see the `page` fixture in fixtures.ts). */
export function passkeyOffer(page: Page): Locator {
  return page.getByRole('dialog', { name: 'Sign in faster with a passkey?' });
}

/**
 * Answers "Not now" to the one-time post-sign-in passkey offer
 * (PasskeyEnrollmentOffer) whenever it opens. It appears only after an async
 * passkey lookup, so it can land after the dashboard has rendered and block
 * whatever the page does next.
 *
 * The `page` fixture installs this for every test. A spec or helper that
 * builds its own context with `browser.newContext()` bypasses the fixture, so
 * it must call this itself (provisionWorkerUser included: without it the
 * modal can aria-hide the dashboard heading before the worker login wait
 * observes it, timing out nightly #3958). A spec that exercises the offer
 * itself imports `passkeyOffer` from here and calls
 * `page.removeLocatorHandler(passkeyOffer(page))` first.
 */
export async function dismissPasskeyOffer(page: Page): Promise<void> {
  await page.addLocatorHandler(passkeyOffer(page), async (dialog) => {
    await dialog.getByRole('button', { name: 'Not now' }).click();
  });
}
