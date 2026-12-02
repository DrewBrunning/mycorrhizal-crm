import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import { ANDROID_PATH, generate, loadThemes, tsString, WEB_CSS_PATH, WEB_TOKENS_PATH } from './generate.mjs';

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
});

test('web tokens carry each theme description', () => {
  const ts = generate('web', themes)[WEB_TOKENS_PATH];
  assert.match(ts, /  description: string;/);
  for (const t of themes) assert.ok(ts.includes(`description: ${tsString(t.description)}`), t.id);
});

// Labels and descriptions are free text: a quote, backslash or line break must
// reach the generated TypeScript as an escaped literal that reads back verbatim.
test('free-text strings are escaped into valid TypeScript literals', () => {
  const tricky = "Cook's \\ blue,\nwith a 'quote' and \u2028 separator.";
  const edited = themes.map((t) => (t.id === 'mycorrhizal' ? { ...t, label: tricky, description: tricky } : t));
  const ts = generate('web', edited)[WEB_TOKENS_PATH];
  const literal = /^ {4}(label|description): ('(?:[^'\\\n]|\\.)*'),$/gm;
  const seen = [...ts.matchAll(literal)].filter(([, , lit]) => lit.includes('Cook'));
  assert.equal(seen.length, 2, 'label and description are each one well-formed single-line literal');
  for (const [, , lit] of seen) assert.equal(runInNewContext(lit), tricky);
});

test('unknown target is an error', () => {
  assert.throws(() => generate('ios', themes), /unknown target/);
});

// #3107: Android carries the tier widths too (web parity, #3045). Explicit values pass through;
// an absent field resolves in the generator to web's defaults (1 / 2), never in Kotlin.
test('android ThemePalette carries borderWidth and focusRingWidth (#3107)', () => {
  const std = { ...fixture('pass-standard'), id: 'no-widths' };
  delete std.borderWidth;
  delete std.focusRingWidth;
  const kt = generate('android', [...themes, fixture('pass-high-contrast'), std])[ANDROID_PATH];
  assert.match(kt, /data class ThemePalette\([^)]*\n    val borderWidth: Int,\n    val focusRingWidth: Int(,\n|\n\))/);
  const entry = (id) => {
    const m = kt.match(new RegExp(`^ {8}"${id}" to ThemePalette\\(([\\s\\S]*?)^ {8}\\)`, 'm'));
    assert.ok(m, `${id} entry missing`);
    return m[1];
  };
  for (const [id, border, ring] of [['pass-high-contrast', 2, 3], ['high-contrast', 2, 3], ['no-widths', 1, 2], ['mycorrhizal', 1, 2]]) {
    const body = entry(id);
    assert.match(body, new RegExp(`\\n {12}borderWidth = ${border},\\n {12}focusRingWidth = ${ring}(,\\n|\\n$)`), `${id} widths`);
  }
});

// #3114: the AAA brand-bar claim reaches Android so ThemeContrastTest can hold the light brand
// pair to 7:1 where a theme makes it. An absent field resolves in the generator to false.
test('android ThemePalette carries aaaBrandSurface (#3114)', () => {
  const claimed = { ...fixture('pass-aaa-brand'), id: 'claims-aaa' };
  const plain = { ...fixture('pass-standard'), id: 'no-claim' };
  delete plain.aaaBrandSurface;
  const kt = generate('android', [...themes, claimed, plain])[ANDROID_PATH];
  assert.match(kt, /data class ThemePalette\([^)]*\n    val focusRingWidth: Int,\n    val aaaBrandSurface: Boolean\n\)/);
  const entry = (id) => {
    const m = kt.match(new RegExp(`^ {8}"${id}" to ThemePalette\\(([\\s\\S]*?)^ {8}\\)`, 'm'));
    assert.ok(m, `${id} entry missing`);
    return m[1];
  };
  const shipped = Object.fromEntries(themes.map((t) => [t.id, t.aaaBrandSurface === true]));
  assert.equal(shipped.mycorrhizal, true, 'fixture sanity: the default theme claims AAA');
  for (const [id, aaa] of [['claims-aaa', true], ['no-claim', false], ...Object.entries(shipped)]) {
    assert.match(entry(id), new RegExp(`\\n {12}focusRingWidth = \\d+,\\n {12}aaaBrandSurface = ${aaa}\\n$`), `${id} aaaBrandSurface`);
  }
});

test('android ThemePalette carries each mode avatar palette (#3183)', () => {
  const kt = generate('android', themes)[ANDROID_PATH];
  assert.match(kt, /data class AvatarColor\(val main: Color, val contrastText: Color\)/);
  assert.match(kt, /val lightAvatar: List<AvatarColor>,\n\s+val darkAvatar: List<AvatarColor>,/);
  const fills = kt.match(/AvatarColor\(Color\(0x[0-9A-F]{8}\), Color\(0x[0-9A-F]{8}\)\)/g) ?? [];
  assert.equal(fills.length, themes.length * 16);
});
