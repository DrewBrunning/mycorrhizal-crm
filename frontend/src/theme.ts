// theme.ts -- the default (Mycorrhizal) theme as ready-made MUI themes.
//
// Colours live in assets/themes/mycorrhizal.json and reach the app through
// scripts/themes/generate.mjs -> themes/generated/tokens.ts; the MUI overrides
// live in themes/buildTheme.ts. This file only keeps the long-standing
// `lightTheme` / `darkTheme` exports (tests and tooling import them); the app
// itself builds the user's chosen theme in AppThemeProvider.
import { buildThemeFor, DEFAULT_THEME_ID } from './themes';

export const lightTheme = buildThemeFor(DEFAULT_THEME_ID, 'light');
export const darkTheme = buildThemeFor(DEFAULT_THEME_ID, 'dark');
