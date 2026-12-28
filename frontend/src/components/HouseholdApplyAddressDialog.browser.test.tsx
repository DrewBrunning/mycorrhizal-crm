import { Box } from '@mui/material';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import type { Contact } from '../api/contacts';
import { applyHouseholdAddress, type Household, type HouseholdMember } from '../api/households';
import i18n from '../i18n/config';
import HouseholdApplyAddressDialog from './HouseholdApplyAddressDialog';
import HouseholdList from './HouseholdList';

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

test('household card with a long member name fits 375px without horizontal overflow', async () => {
  await page.viewport(375, 812);
  await i18n.changeLanguage('en');
  const longName = 'E2EApplyAVeryLongUnbrokenContactNameToken12345';
  const members: HouseholdMember[] = [
    { id: 1, household_id: 'h1', member_vcard_uid: 'alice-uid', role: 'adult' },
    { id: 2, household_id: 'h1', member_vcard_uid: 'bob-uid', role: 'child' },
  ];
  render(
    <ThemeProvider theme={createTheme()}>
      <Box sx={{ p: 2 }}>
        <HouseholdList
          households={[household]}
          members={members}
          contactsByUid={
            new Map<string, Contact>([
              ['alice-uid', { ID: 1, uid: 'alice-uid', firstname: longName, lastname: 'Anderson' }],
              ['bob-uid', { ID: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' }],
            ])
          }
          suggestPendingId={null}
          onEdit={vi.fn()}
          onDelete={vi.fn()}
          onSuggest={vi.fn()}
          onApplyAddress={vi.fn()}
          onAddMember={vi.fn()}
          onRemoveMember={vi.fn()}
          onRoleChange={vi.fn()}
        />
      </Box>
    </ThemeProvider>,
  );

  expect(await screen.findByText(`${longName} Anderson`)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Apply address to members' })).toBeInTheDocument();
  expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
  const card = screen
    .getByRole('button', { name: 'Apply address to members' })
    .closest('.MuiPaper-root');
  expect(card).not.toBeNull();
  expect((card as HTMLElement).scrollWidth).toBeLessThanOrEqual((card as HTMLElement).clientWidth);
});

test('arrowing to the other mode keeps keyboard focus on the chosen radio', async () => {
  await page.viewport(800, 800);
  await i18n.changeLanguage('en');
  vi.mocked(applyHouseholdAddress)
    .mockResolvedValueOnce({
      dry_run: true,
      mode: 'fill_empty',
      sensitive_source: { triggered: false, member_vcard_uids: [] },
      members: [{ member_vcard_uid: 'alice-uid', outcome: 'added', revision: 'rev-1' }],
    })
    // The second preview never answers, so the dialog stays in its loading state.
    .mockReturnValue(new Promise(() => {}));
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
  await screen.findByText('Will add');

  screen.getByRole('radio', { name: 'Fill empty home addresses' }).focus();
  await userEvent.keyboard('{ArrowDown}');

  const replace = screen.getByRole('radio', { name: 'Replace home addresses' });
  await vi.waitFor(() => expect(replace).toBeChecked());
  // Give the focus trap a chance to move focus before asserting it stayed.
  await new Promise((resolve) => setTimeout(resolve, 150));
  expect(document.activeElement).toBe(replace);
});

test.each([
  [1024, 'desktop'],
  [375, 'phone'],
])('the open add-member form fills the household card at %ipx (%s)', async (width) => {
  await page.viewport(width, 812);
  await i18n.changeLanguage('en');
  render(
    <ThemeProvider theme={createTheme()}>
      <Box sx={{ p: 2 }}>
        <HouseholdList
          households={[household]}
          members={[]}
          contactsByUid={contactsByUid}
          suggestPendingId={null}
          onEdit={vi.fn()}
          onDelete={vi.fn()}
          onSuggest={vi.fn()}
          onApplyAddress={vi.fn()}
          onAddMember={vi.fn()}
          onRemoveMember={vi.fn()}
          onRoleChange={vi.fn()}
        />
      </Box>
    </ThemeProvider>,
  );
  await userEvent.click(screen.getByRole('button', { name: 'Add Member' }));

  const search = screen.getByPlaceholderText('Search contacts…');
  const card = search.closest('.MuiPaper-root') as HTMLElement;
  const form = search.closest('.MuiAutocomplete-root')?.parentElement?.parentElement as HTMLElement;
  const style = getComputedStyle(card);
  const contentWidth =
    card.clientWidth - Number.parseFloat(style.paddingLeft) - Number.parseFloat(style.paddingRight);
  expect(Math.abs(form.getBoundingClientRect().width - contentWidth)).toBeLessThanOrEqual(1);
  expect(card.scrollWidth).toBeLessThanOrEqual(card.clientWidth);
  expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
});
