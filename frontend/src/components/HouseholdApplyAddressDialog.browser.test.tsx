import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import type { Contact } from '../api/contacts';
import { applyHouseholdAddress, type Household } from '../api/households';
import i18n from '../i18n/config';
import HouseholdApplyAddressDialog from './HouseholdApplyAddressDialog';

// Real-browser tier (issue #2539): the sensitive preview at phone width must
// fit every locale without horizontal overflow and keep its action targets at
// least 44px. jsdom has no layout engine, so neither can be proven there.
afterEach(cleanup);

vi.mock('../api/households', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/households')>();
  return { ...actual, applyHouseholdAddress: vi.fn() };
});

const household: Household = {
  id: 'h1',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  name: 'Smith Family',
  type: 'family_unit',
  address: {
    components: [
      { kind: 'name', value: '1 Main St' },
      { kind: 'locality', value: 'Springfield' },
    ],
  },
};

const contactsByUid = new Map<string, Contact>([
  ['alice-uid', { ID: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Anderson' }],
  ['bob-uid', { ID: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' }],
]);

beforeEach(() => {
  vi.mocked(applyHouseholdAddress).mockResolvedValue({
    dry_run: true,
    mode: 'fill_empty',
    sensitive_source: { triggered: true, member_vcard_uids: ['alice-uid'] },
    members: [
      { member_vcard_uid: 'alice-uid', outcome: 'unchanged', revision: 'rev-1' },
      {
        member_vcard_uid: 'bob-uid',
        outcome: 'replaced',
        revision: 'rev-2',
        previous_address: {
          components: [
            { kind: 'name', value: '77 A very long previous street name' },
            { kind: 'locality', value: 'Shelbyville' },
          ],
        },
      },
    ],
  });
});

test.each(['en', 'de', 'es', 'fr', 'it', 'nl'])(
  'apply-address dialog fits 375px and keeps 44px targets in %s',
  async (lng) => {
    await page.viewport(375, 812);
    await i18n.changeLanguage(lng);
    render(
      <ThemeProvider theme={createTheme()}>
        <HouseholdApplyAddressDialog
          open
          household={household}
          contactsByUid={contactsByUid}
          onClose={vi.fn()}
          onApplied={vi.fn()}
        />
      </ThemeProvider>,
    );

    const dialog = await screen.findByRole('dialog', {
      name: i18n.t('household.applyAddress.title'),
    });
    await screen.findByText(i18n.t('household.applyAddress.preview.replaced'));
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
    expect(dialog.scrollWidth).toBeLessThanOrEqual(dialog.clientWidth);

    const buttons = Array.from(dialog.querySelectorAll('button'));
    expect(buttons.length).toBeGreaterThanOrEqual(2);
    for (const button of buttons) {
      const box = button.getBoundingClientRect();
      expect(box.height).toBeGreaterThanOrEqual(44);
      expect(box.right).toBeLessThanOrEqual(375);
      expect(box.left).toBeGreaterThanOrEqual(0);
    }
    for (const label of Array.from(dialog.querySelectorAll('label'))) {
      const box = label.getBoundingClientRect();
      expect(box.height).toBeGreaterThanOrEqual(44);
    }
    await i18n.changeLanguage('en');
  },
);
