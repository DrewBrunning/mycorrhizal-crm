import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import {
  type FieldDefinition,
  getFieldDefinitions,
  previewFieldDefinitionMigration,
} from '../api/fieldDefinitions';
import { SnackbarProvider } from '../context/SnackbarContext';
import i18n from '../i18n/config';
import CustomFieldsSettings from './CustomFieldsSettings';
import MigrateFieldDialog from './MigrateFieldDialog';

// Real-browser tier (issue #2539): the retired section's row actions must fit
// the Settings card in every locale at phone width, without horizontal
// overflow, and every action must be at least a 44px touch target. jsdom has
// no layout engine, so neither can be proven there.
afterEach(cleanup);

vi.mock('../api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/fieldDefinitions')>();
  return { ...actual, getFieldDefinitions: vi.fn(), previewFieldDefinitionMigration: vi.fn() };
});

function def(overrides: Partial<FieldDefinition>): FieldDefinition {
  return {
    id: 'a',
    label: 'Pronouns',
    key: 'pronouns',
    target: 'contact',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

beforeEach(() => {
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [
      def({}),
      def({
        id: 'r',
        label: 'Spitzname aus der alten Adressliste',
        key: 'old_nickname',
        retired_at: '2026-02-01T00:00:00Z',
      }),
    ],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
});

test.each(['en', 'de', 'es', 'fr', 'it'])(
  'retired section fits a 375px viewport and keeps 44px targets in %s',
  async (lng) => {
    await page.viewport(375, 812);
    await i18n.changeLanguage(lng);
    render(
      <ThemeProvider theme={createTheme()}>
        <SnackbarProvider>
          <div style={{ width: 343 }}>
            <CustomFieldsSettings />
          </div>
        </SnackbarProvider>
      </ThemeProvider>,
    );

    const region = await screen.findByRole('region', {
      name: i18n.t('settings.customFields.retired.title'),
    });
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
    expect(region.scrollWidth).toBeLessThanOrEqual(region.clientWidth);
    const buttons = Array.from(region.querySelectorAll('button'));
    expect(buttons).toHaveLength(2);
    for (const button of buttons) {
      const box = button.getBoundingClientRect();
      expect(box.height).toBeGreaterThanOrEqual(44);
      expect(box.right).toBeLessThanOrEqual(375);
      expect(box.left).toBeGreaterThanOrEqual(0);
    }
    await i18n.changeLanguage('en');
  },
);

// #3376: the migration review dialog must fit a phone in every locale, with
// every action at least a 44px touch target.
test.each(['en', 'de', 'es', 'fr', 'it'])(
  'migration review dialog fits a 375px viewport and keeps 44px targets in %s',
  async (lng) => {
    await page.viewport(375, 812);
    await i18n.changeLanguage(lng);
    vi.mocked(previewFieldDefinitionMigration).mockResolvedValue({
      total_values: 5,
      migrated: 3,
      dropped: 2,
      drop_reasons: { invalid_value: 2 },
      sample_migrated_entity_ids: ['11111111-1111-4111-8111-111111111111'],
      sample_dropped_entity_ids: ['22222222-2222-4222-8222-222222222222'],
    });
    render(
      <ThemeProvider theme={createTheme()}>
        <MigrateFieldDialog
          from={def({})}
          newDefinition={{ label: 'Level', key: 'level_v2', type: 'number' }}
          onClose={vi.fn()}
          onApplied={vi.fn()}
          onRetireOld={vi.fn()}
        />
      </ThemeProvider>,
    );

    const dialog = await screen.findByRole('dialog');
    await screen.findByText(/11111111-1111-4111-8111-111111111111/);
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
    expect(dialog.scrollWidth).toBeLessThanOrEqual(dialog.clientWidth);
    const buttons = Array.from(dialog.querySelectorAll('button'));
    expect(buttons.length).toBeGreaterThanOrEqual(3);
    for (const button of buttons) {
      const box = button.getBoundingClientRect();
      expect(box.height).toBeGreaterThanOrEqual(44);
      expect(box.right).toBeLessThanOrEqual(375);
      expect(box.left).toBeGreaterThanOrEqual(0);
    }
    await i18n.changeLanguage('en');
  },
);
