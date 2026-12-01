import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { AppThemeProvider } from '../AppThemeProvider';
// Registers the app's i18n instance: the logo resolves `app.title` through it.
import '../i18n/config';
import en from '../i18n/locales/en.json';
import { buildThemeFor, THEMES } from '../themes';
import BrandLogo from './BrandLogo';

// #2536: the logo's accessible name was the one hardcoded string the
// pseudo-locale pass found in the app shell. It is UI copy like any other and
// now comes from `app.title` -- so a brand rename reaches it, and the qps
// pseudo-locale renders it bracketed like every other translated string.
// (The value is a proper noun, so it is identical in every locale.)
afterEach(cleanup);

const renderLogo = (themeId = 'mycorrhizal', mode: 'light' | 'dark' = 'light') =>
  render(
    <AppThemeProvider forced={{ themeId, mode }}>
      <BrandLogo />
    </AppThemeProvider>,
  );

test('names the logo from the app title translation', () => {
  renderLogo();
  expect(screen.getByRole('img', { name: en.app.title })).toBeInTheDocument();
});

test.each(THEMES.flatMap((theme) => [[theme.id, 'light'] as const, [theme.id, 'dark'] as const]))(
  'paints the mark with %s primary in %s mode',
  (themeId, mode) => {
    const expected = buildThemeFor(themeId, mode).palette.primary.main;
    renderLogo(themeId, mode);
    expect(screen.getByRole('img', { name: en.app.title })).toHaveStyle({
      backgroundColor: expected,
    });
  },
);

test('a height-only logo keeps the square mark aspect ratio', () => {
  render(
    <AppThemeProvider forced={{ themeId: 'mycorrhizal', mode: 'light' }}>
      <BrandLogo height={150} />
    </AppThemeProvider>,
  );
  expect(screen.getByRole('img', { name: en.app.title })).toHaveStyle({
    width: '150px',
    height: '150px',
  });
});
