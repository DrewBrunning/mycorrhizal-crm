import { expect, test, waitForLoading } from './fixtures';

// Issue #1481: routes in App.tsx that exist only to forward an old URL to its
// new home. Each is a bookmark someone may still hold, so the forward must
// land on the real page through the shipped router (and keep the query the
// target needs), not just compile.

test.describe('Legacy route redirects', () => {
  test('/api-tokens forwards to /settings/account, which hosts the API Tokens card', async ({
    page,
  }) => {
    await page.goto('/api-tokens');
    await waitForLoading(page);
    await expect(page).toHaveURL(/\/settings\/account$/);
    await expect(page.getByRole('heading', { name: 'API Tokens' })).toBeVisible();
  });

  test('Back from the /api-tokens forward leaves it instead of forwarding again (#3893)', async ({
    page,
  }) => {
    await page.goto('/contacts');
    await waitForLoading(page);
    await page.goto('/api-tokens');
    await expect(page).toHaveURL('/settings/account');
    await expect(page.getByRole('heading', { name: 'API Tokens' })).toBeVisible();

    await page.goBack();
    await expect(page).toHaveURL('/contacts');
    await expect(page.getByRole('heading', { level: 1, name: 'Contacts' })).toBeVisible();
    await waitForLoading(page);
  });

  test('an unknown URL renders the not-found page with routes back (issue #1793)', async ({
    page,
  }) => {
    await page.goto('/definitely-not-a-route');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: /page not found/i })).toBeVisible();
    await expect(page.getByRole('link', { name: /go to contacts/i })).toHaveAttribute(
      'href',
      '/contacts',
    );
    await expect(page.getByRole('link', { name: /go to dashboard/i })).toHaveAttribute('href', '/');
    await expect(page).toHaveTitle(/page not found/i);
  });

  test('/tags forwards to the Tags tab of Circles & Tags', async ({ page }) => {
    await page.goto('/tags');
    await waitForLoading(page);
    await expect(page).toHaveURL(/\/circles\?tab=tags$/);
    await expect(
      page
        .getByRole('group', { name: 'Group views' })
        .getByRole('link', { name: 'Tags', exact: true }),
    ).toHaveAttribute('aria-current', 'page');
  });
});
