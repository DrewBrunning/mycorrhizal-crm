import { expect, test } from 'vitest';
import { getThemeDefinition } from './index';

test('mycorrhizal light mode layers its cream surfaces over a darker canvas', () => {
  const roles = getThemeDefinition('mycorrhizal').tokens.light;
  // Sidebar, cards and panels share the raised cream; the page canvas is the
  // darker warm tone, so elevation reads by lightness rather than a white card.
  expect(roles.background.paper).toBe(roles.surface.raised);
  expect(roles.background.paper).not.toBe(roles.background.default);
  expect(roles.surface.raised.toUpperCase()).not.toBe('#FFFFFF');
});
