// Pins which repeated-accessible-name checks the populated sweep runs per
// route (#2920 review): the shell chrome on every route, and the whole page on
// the populated contact detail, so a #2911-class duplicate outside the three
// states accessibleNames.spec.ts scans is caught by the nightly sweep.
import { describe, expect, it } from 'vitest';
import { SETTINGS_AREAS } from '../src/settingsAreas';
import {
  ADMIN_ROUTES,
  REPEATED_NAME_CHROME_SELECTOR,
  ROUTE_EXEMPTIONS,
  repeatedNameContextsFor,
} from './populatedRoutes';

describe('repeatedNameContextsFor', () => {
  it('always checks the app bar and navigation chrome', () => {
    expect(REPEATED_NAME_CHROME_SELECTOR).toContain('header');
    expect(REPEATED_NAME_CHROME_SELECTOR).toContain('nav');
    for (const route of ['/', '/contacts', '/settings', '/contacts/:id']) {
      expect(repeatedNameContextsFor(route)).toContain(REPEATED_NAME_CHROME_SELECTOR);
    }
  });

  it('checks the whole page on the populated contact detail only', () => {
    expect(repeatedNameContextsFor('/contacts/:id')).toContain('body');
    expect(repeatedNameContextsFor('/contacts')).not.toContain('body');
  });
});

// #3893 TC7: a sweep that opened an admin settings group as a member would scan
// a page no member is offered, and one missing here would never be scanned as an admin.
describe('settings routes in the populated sweeps (#3893)', () => {
  it('scans every admin-only settings group, and only those, as the admin', () => {
    const adminOnly = SETTINGS_AREAS.filter((area) => area.adminOnly).map((area) => area.path);
    expect(adminOnly).toEqual(['/settings/administration']);
    expect(ADMIN_ROUTES.filter((route) => route.startsWith('/settings'))).toEqual(adminOnly);
  });

  it('exempts only the known redirects, and names the page /api-tokens moved to', () => {
    expect(Object.keys(ROUTE_EXEMPTIONS).sort()).toEqual(['/api-tokens', '/register', '/tags']);
    expect(ROUTE_EXEMPTIONS['/api-tokens']).toContain('/settings/account');
  });
});
