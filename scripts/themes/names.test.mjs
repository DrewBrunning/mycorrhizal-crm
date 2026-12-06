// Theme naming contract: every theme has a Title Case name and a one-line
// sentence-case description (the naming rule in assets/themes/README.md).
// The shipped table is pinned so a rename is a deliberate edit here.
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { loadThemes } from './generate.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const themes = loadThemes(join(here, '..', '..', 'assets', 'themes'));

// Everyday themes are keyed by their name; accessibility themes keep a key
// that says what they are for.
const SHIPPED = {
  mycorrhizal: ['Mycorrhizal', 'Moss green on warm cream.'],
  cornflower: ['Cornflower', 'Crisp blue on cool white.'],
  inkcap: ['Inkcap', 'Greyscale, with no colour.'],
  deuteranopia: ['Indigo Milkcap', 'Red-green safe, for deuteranopia and deuteranomaly.'],
  protanopia: ['Violet Cort', 'Red-green safe, for protanopia and protanomaly.'],
  tritanopia: ['Wild Orchid', 'Blue-yellow safe, for tritanopia.'],
  'high-contrast': ['Gentian', 'Maximum contrast, with thicker borders and focus rings.'],
  'low-contrast': ['Lichen', 'Reduced glare, with softer contrast for light sensitivity.'],
};

test('the shipped theme names and descriptions are the agreed set', () => {
  const actual = Object.fromEntries(themes.map((t) => [t.id, [t.label, t.description]]));
  assert.deepEqual(actual, SHIPPED);
});

test('every theme name is Title Case', () => {
  for (const t of themes) {
    for (const word of t.label.split(/[\s-]+/)) {
      assert.match(word, /^[A-Z]/, `${t.id}: "${t.label}" word "${word}" is not capitalised`);
    }
  }
});

test('every description is one sentence-case sentence', () => {
  for (const t of themes) {
    assert.match(t.description, /^[A-Z][^.]*\.$/, `${t.id}: "${t.description}"`);
  }
});
