import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import '../i18n/config';
import { listSavedContactViews, type SavedContactView } from '../api/savedViews';
import { SnackbarProvider } from '../context/SnackbarContext';
import SavedViewsBar from './SavedViewsBar';

vi.mock('../api/savedViews', () => ({
  listSavedContactViews: vi.fn(),
  createSavedContactView: vi.fn(),
  renameSavedContactView: vi.fn(),
  deleteSavedContactView: vi.fn(),
}));

afterEach(cleanup);

// Issue #3835 TC18: ten views with names at the 100-character limit, on a phone.
const views: SavedContactView[] = Array.from({ length: 10 }, (_, i) => ({
  id: `view-${i}`,
  // Half unbroken, half with spaces: neither may widen the page.
  name:
    i % 2 ? `${i}`.padEnd(100, 'W') : `${i} ${'very long name '.repeat(7)}`.slice(0, 100).trim(),
  search: '',
  circle_id: null,
  circle_name: null,
  favorites: true,
  has_contact_info: false,
  include_archived: false,
  sort: 'name',
  order: 'asc',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
}));

test('ten long-named views fit a 360px screen with 44px targets', async () => {
  await page.viewport(360, 740);
  vi.mocked(listSavedContactViews).mockResolvedValue(views);
  render(
    <ThemeProvider theme={createTheme()}>
      <SnackbarProvider>
        <div style={{ padding: 16 }}>
          <SavedViewsBar
            filters={{
              search: '',
              circleName: '',
              favorites: true,
              hasContactInfo: false,
              includeArchived: false,
              sort: 'name',
              order: 'asc',
            }}
            circles={[]}
            onApply={() => {}}
          />
        </div>
      </SnackbarProvider>
    </ThemeProvider>,
  );
  await screen.findByRole('button', { name: views[0].name });

  expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(window.innerWidth);
  for (const view of views) {
    // Full name for assistive technology and on hover, even when truncated.
    const chip = screen.getByRole('button', { name: view.name });
    expect(chip.title).toBe(view.name);
    const menu = screen.getByRole('button', { name: `Actions for ${view.name}` });
    for (const target of [chip, menu]) {
      const box = target.getBoundingClientRect();
      expect(box.left, view.name).toBeGreaterThanOrEqual(0);
      expect(box.right, view.name).toBeLessThanOrEqual(window.innerWidth);
      expect(box.height, view.name).toBeGreaterThanOrEqual(44);
    }
    expect(menu.getBoundingClientRect().width).toBeGreaterThanOrEqual(44);
  }
  const save = screen.getByRole('button', { name: 'Save view' });
  expect(save.getBoundingClientRect().height).toBeGreaterThanOrEqual(44);
});
