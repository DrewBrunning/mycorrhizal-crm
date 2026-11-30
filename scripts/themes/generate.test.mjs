import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { ANDROID_PATH, generate, loadThemes, WEB_CSS_PATH, WEB_TOKENS_PATH } from './generate.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, '..', '..');
const themes = loadThemes(join(root, 'assets', 'themes'));
const fixture = (n) => JSON.parse(readFileSync(join(here, 'testdata', `${n}.json`), 'utf8'));

// Drift: the committed artifacts must equal the generator's output.
for (const [target, paths] of [['web', [WEB_TOKENS_PATH, WEB_CSS_PATH]], ['android', [ANDROID_PATH]]]) {
  test(`${target} artifacts are up to date (regenerate: node scripts/themes/generate.mjs --target ${target})`, () => {
    const out = generate(target, themes);
    assert.deepEqual(Object.keys(out).sort(), [...paths].sort());
    for (const [rel, content] of Object.entries(out)) {
      assert.equal(readFileSync(join(root, rel), 'utf8'), content, `${rel} drifted`);
    }
  });
}

test('a new theme file flows into web and Android artifacts with no code edits', () => {
  const all = [...themes, fixture('pass-high-contrast')];
  const web = generate('web', all);
  assert.match(web[WEB_TOKENS_PATH], /'pass-high-contrast': \{/);
  assert.match(web[WEB_CSS_PATH], /\[data-theme="pass-high-contrast"\]\[data-color-mode="dark"\]/);
  const kt = generate('android', all)[ANDROID_PATH];
  assert.match(kt, /"pass-high-contrast" to ThemePalette\(/);
  assert.match(kt, /tier = ThemeTier\.HIGH_CONTRAST/);
  assert.match(kt, /group = ThemeGroup\.ACCESSIBILITY/);
});

test('themes are ordered by group then sortOrder', () => {
  const a = { ...fixture('pass-standard'), id: 'zzz', group: 'everyday', sortOrder: 5 };
  const kt = generate('android', [...themes, a, fixture('pass-low-contrast')])[ANDROID_PATH];
  const order = [...kt.matchAll(/^ {8}"([a-z-]+)" to ThemePalette/gm)].map((m) => m[1]);
  // Only the relative order of the ids this test controls: shipped themes may be added freely.
  const mine = order.filter((id) => ['zzz', 'mycorrhizal', 'pass-low-contrast'].includes(id));
  assert.deepEqual(mine, ['zzz', 'mycorrhizal', 'pass-low-contrast']);
});

test('generation refuses a theme that fails the standard, naming the pair', () => {
  assert.throws(() => generate('web', [...themes, fixture('fail-text-primary')]), /text\.primary on background\.default/);
});

test('generation requires the default theme', () => {
  assert.throws(() => generate('web', [fixture('pass-standard')]), /default theme "mycorrhizal" is missing/);
});

test('web css scopes the default theme on :root too, and uses semantic names', () => {
  const css = generate('web', themes)[WEB_CSS_PATH];
  assert.match(css, /^:root,\n\[data-theme="mycorrhizal"\]\[data-color-mode="light"\] \{/m);
  for (const v of ['--color-surface-raised', '--color-border-subtle', '--color-text-on-brand-muted', '--color-focus-ring', '--color-primary-contrast-text']) {
    assert.ok(css.includes(v), v);
  }
});

test('web tokens carry each theme avatar palette', () => {
  const ts = generate('web', themes)[WEB_TOKENS_PATH];
  assert.match(ts, /avatar: \{ main: string; contrastText: string \}\[\];/);
  assert.match(ts, /avatar: \[\n\s+\{\n\s+main: '#[0-9A-F]{6}',\n\s+contrastText: '#[0-9A-F]{6}'/);
  const css = generate('web', themes)[WEB_CSS_PATH];
  assert.ok(css.includes('--color-avatar-1'));
  assert.ok(css.includes('--color-avatar-1-contrast'));
});

test('unknown target is an error', () => {
  assert.throws(() => generate('ios', themes), /unknown target/);
});
