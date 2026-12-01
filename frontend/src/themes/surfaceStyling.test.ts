import { expect, test } from 'vitest';
import { buildThemeFor } from './index';

// #3047 follow-up: one surface and one elevation vocabulary. Cards use the
// raised surface (the same fill as <Surface variant="panel">), and only
// floating layers keep a shadow; contained buttons must not reintroduce one.
test.each(['light', 'dark'] as const)('cards use the raised surface in %s mode', (mode) => {
  const theme = buildThemeFor('mycorrhizal', mode);
  const root = theme.components?.MuiCard?.styleOverrides?.root as
    | { backgroundColor?: string }
    | undefined;
  expect(root?.backgroundColor).toBe(theme.palette.surface.raised);
});

test.each(['light', 'dark'] as const)('contained buttons are flat in %s mode', (mode) => {
  const theme = buildThemeFor('mycorrhizal', mode);
  const root = theme.components?.MuiButton?.styleOverrides?.root as
    | { boxShadow?: string; '&:hover'?: { boxShadow?: string } }
    | undefined;
  expect(root?.boxShadow).toBe('none');
  expect(root?.['&:hover']?.boxShadow).toBe('none');
});
