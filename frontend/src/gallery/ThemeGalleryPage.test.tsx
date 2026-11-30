import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { expectValidAriaReferences } from '../testSupport/a11y';
import { expectNoA11yViolations } from '../testSupport/axe';
import { forcedThemeFromSearch } from './query';
import { SECTIONS } from './sections';
import ThemeGalleryPage from './ThemeGalleryPage';

beforeEach(() => window.localStorage.clear());
afterEach(() => {
  cleanup();
  window.localStorage.clear();
});

const renderGallery = (search = '') =>
  render(
    <AppThemeProvider forced={forcedThemeFromSearch(search)}>
      <ThemeGalleryPage />
    </AppThemeProvider>,
  );

test('every section renders under its gallery test id', () => {
  renderGallery();
  expect(SECTIONS.length).toBeGreaterThanOrEqual(11);
  for (const section of SECTIONS) {
    expect(screen.getByTestId(`gallery-${section.id}`)).toHaveTextContent(section.title);
  }
  expect(screen.getByTestId('gallery-roles')).toBeInTheDocument();
});

test('the section list covers the required element kinds', () => {
  expect(SECTIONS.map((s) => s.id)).toEqual(
    expect.arrayContaining([
      'typography',
      'buttons',
      'forms',
      'feedback',
      'surfaces',
      'data',
      'navigation',
      'overlays',
      'indicators',
      'states',
      'samples',
    ]),
  );
});

test('buttons cover every supported colour x variant, plus focus-visible and disabled', () => {
  renderGallery();
  const section = screen.getByTestId('gallery-buttons').closest('section') as HTMLElement;
  const buttons = within(section).getAllByRole('button');
  // contained: 6 colours + focus-visible + disabled; outlined/text: 5 (no
  // secondary) + focus-visible + disabled.
  expect(buttons).toHaveLength(22);
  expect(buttons.filter((b) => (b as HTMLButtonElement).disabled)).toHaveLength(3);
  // Secondary is fill/non-text only: the contained sample is the only one.
  expect(buttons.filter((b) => b.textContent === 'secondary')).toHaveLength(1);
});

test('the roles panel lists every role and a tier verdict', () => {
  renderGallery();
  expect(screen.getByTestId('gallery-roles-verdict')).toHaveTextContent(
    'Tier standard: all pairs pass',
  );
  expect(screen.getByText(/primary\.main/, { selector: 'span' })).toBeInTheDocument();
  expect(screen.getAllByRole('row').length).toBeGreaterThan(20);
});

test('the query selects theme and mode for this page load only', () => {
  expect(forcedThemeFromSearch('?theme=mycorrhizal&mode=dark')).toEqual({
    themeId: 'mycorrhizal',
    mode: 'dark',
  });
  expect(forcedThemeFromSearch('?theme=no-such-theme&mode=sideways')).toEqual({
    themeId: 'mycorrhizal',
    mode: 'light',
  });
  expect(forcedThemeFromSearch('')).toEqual({ themeId: 'mycorrhizal', mode: 'light' });
  renderGallery('?mode=dark');
  expect(screen.getByTestId('gallery-current')).toHaveTextContent('mode: dark');
  expect(document.documentElement.getAttribute('data-color-mode')).toBe('dark');
  expect(window.localStorage.length).toBe(0);
});

test('has no structural axe violations and valid ARIA references', async () => {
  renderGallery();
  expectValidAriaReferences(document.body);
  await expectNoA11yViolations();
});
