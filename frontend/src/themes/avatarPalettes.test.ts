import { expect, test } from 'vitest';
import { buildThemeFor, getThemeDefinition } from './index';

// The three original everyday themes must not look like the same product with
// different primary buttons. Their avatar palettes are part of the theme data,
// not a hash of the primary colour.
test.each(['mycorrhizal', 'graphite', 'professional'])(
  '%s ships eight avatar fills in both modes',
  (id) => {
    for (const mode of ['light', 'dark'] as const) {
      expect(getThemeDefinition(id).tokens[mode].avatar).toHaveLength(8);
    }
  },
);

test('the everyday themes use distinct avatar palettes', () => {
  for (const mode of ['light', 'dark'] as const) {
    const signatures = ['mycorrhizal', 'graphite', 'professional'].map((id) =>
      JSON.stringify(buildThemeFor(id, mode).palette.avatar),
    );
    expect(new Set(signatures).size).toBe(3);
  }
});
