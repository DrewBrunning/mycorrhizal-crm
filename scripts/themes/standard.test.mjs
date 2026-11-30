import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { AAA_BRAND_MIN, checkTheme, KEY_ROLES, MONOCHROMACY_MIN_DELTA_L, NON_TEXT_ROLES, RULES, TEXT_ROLES, VISION_MIN_DELTA } from './standard.mjs';
import { COLOR_ROLES } from './derive.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const load = (name) => JSON.parse(readFileSync(join(here, 'testdata', `${name}.json`), 'utf8'));

test('every pass-* fixture satisfies the standard', () => {
  const names = readdirSync(join(here, 'testdata')).filter((f) => f.startsWith('pass-'));
  assert.ok(names.length >= 4);
  for (const f of names) {
    const r = checkTheme(load(f.replace('.json', '')));
    assert.equal(r.ok, true, `${f}: ${JSON.stringify(r.failures)}`);
  }
});

// fixture -> [mode, pair substring] the failure must name (rule coverage).
const EXPECTED = {
  'fail-text-primary': ['light', 'text.primary on background.default'],
  'fail-text-secondary': ['dark', 'text.secondary on background.paper'],
  'fail-raised-surface': ['dark', 'text.primary on surface.raised'],
  'fail-colour-as-text': ['light', 'warning.main as text on background.paper'],
  'fail-contrast-text': ['dark', 'primary.contrastText on primary.main'],
  'fail-focus-ring': ['light', 'focus.ring on background.paper'],
  'fail-border-strong': ['dark', 'border.strong on background.paper'],
  'fail-border-strong-raised': ['dark', 'border.strong on surface.raised'],
  'fail-secondary-element': ['light', 'secondary.main as element on background.paper'],
  'fail-hover-label': ['light', 'secondary.contrastText on secondary.dark'],
  'fail-dark-as-text': ['light', 'warning.dark as text on background.default'],
  'fail-border-subtle': ['light', 'border.subtle on background.paper'],
  'fail-hc-text-too-bright': ['light', 'text.primary on background.default'],
  'fail-hc-widths': [null, 'borderWidth'],
  'fail-lc-text-too-contrasty': ['light', 'text.primary on background.default'],
  'fail-vision': ['light', 'under protanopia'],
  'fail-missing-dark': [null, 'dark mode is mandatory'],
  'fail-oklch-mismatch': ['light', 'primary.main: oklch does not match hex'],
  'fail-aaa-brand': ['light', 'primary.contrastText on primary.main (AAA brand surface)'],
};

for (const [name, [mode, pair]] of Object.entries(EXPECTED)) {
  test(`${name} fails naming the pair and ratio`, () => {
    const r = checkTheme(load(name));
    assert.equal(r.ok, false);
    const hit = r.failures.find((f) => f.mode === mode && f.pair.includes(pair));
    assert.ok(hit, `no failure for [${mode}] ${pair}; got ${JSON.stringify(r.failures.map((f) => [f.mode, f.pair]))}`);
    assert.ok(hit.required !== undefined);
  });
}

test('every fail-* fixture is covered by EXPECTED', () => {
  const names = readdirSync(join(here, 'testdata')).filter((f) => f.startsWith('fail-')).map((f) => f.replace('.json', ''));
  assert.deepEqual(names.sort(), Object.keys(EXPECTED).sort());
});

test('breaking one value in a passing theme names the pair and ratio', () => {
  const t = load('pass-standard');
  t.light.text.secondary = { hex: '#C0C0C0' };
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.pair === 'text.secondary on background.default');
  assert.ok(f && f.ratio < 4.5 && f.required === '>=4.5' && f.mode === 'light');
});

test('AAA brand claim is only enforced when the theme declares it', () => {
  const t = load('pass-standard');
  t.aaaBrandSurface = true;
  t.light.primary.contrastText = { hex: '#D0D0D0' };
  const f = checkTheme(t).failures.find((x) => x.pair.includes('AAA brand surface'));
  assert.ok(
    f && f.mode === 'light' && f.ratio < AAA_BRAND_MIN && f.required === `>=${AAA_BRAND_MIN}`,
  );
  // The same palette without the claim is not held to the brand pair.
  delete t.aaaBrandSurface;
  assert.equal(checkTheme(t).ok, true);
});

test('aaaBrandSurface must be a boolean', () => {
  const t = load('pass-standard');
  t.aaaBrandSurface = 'yes';
  assert.ok(
    checkTheme(t).failures.some((f) => f.pair.includes('aaaBrandSurface must be a boolean')),
  );
});

test('failure shape carries mode, pair, ratio, required', () => {
  const f = checkTheme(load('fail-text-primary')).failures[0];
  assert.deepEqual(Object.keys(f).sort(), ['mode', 'pair', 'ratio', 'required']);
  assert.equal(typeof f.ratio, 'number');
});

test('themes without vision get advisories, not failures', () => {
  const r = checkTheme(load('pass-standard'));
  assert.equal(r.ok, true);
  assert.ok(r.advisories.length > 0);
  assert.ok(r.advisories.every((a) => a.pair.includes(' under ')));
});

test('vision thresholds are the documented constants', () => {
  assert.equal(VISION_MIN_DELTA, 0.1);
  assert.equal(MONOCHROMACY_MIN_DELTA_L, 0.08);
});

test('monochromacy declares an L-only rule', () => {
  const t = { ...load('pass-standard'), vision: 'monochromacy' };
  const r = checkTheme(t);
  assert.ok(r.failures.every((f) => f.pair.includes('monochromacy') && f.required === `>=${MONOCHROMACY_MIN_DELTA_L}`));
  assert.ok(r.failures.length > 0);
});

test('rejects bad ids, groups and missing key roles', () => {
  const t = load('pass-standard');
  t.id = 'Bad_ID';
  t.group = 'nope';
  delete t.light.text.primary;
  const msgs = checkTheme(t).failures.map((f) => f.pair);
  assert.ok(msgs.some((m) => m.includes('id must be kebab-case')));
  assert.ok(msgs.some((m) => m.includes('group must be')));
  assert.ok(msgs.some((m) => m.includes('light.text.primary is missing')));
});

test('theme.schema.json requires the same key roles the checker does', () => {
  const schema = JSON.parse(readFileSync(join(here, '..', '..', 'assets', 'themes', 'theme.schema.json'), 'utf8'));
  const roles = schema.$defs.roles;
  assert.deepEqual([...roles.required].sort(), [...new Set(KEY_ROLES.map((r) => r.split('.')[0]))].sort());
  assert.deepEqual(schema.required.sort(), ['dark', 'group', 'id', 'label', 'light', 'sortOrder', 'tier']);
});

test('every colour role has an explicit usage class, and every tier defines every contrast rule', () => {
  // Secondary is a fill/non-text role; every other colour is also text.
  assert.deepEqual([...NON_TEXT_ROLES].sort(), [...COLOR_ROLES].sort());
  assert.deepEqual([...TEXT_ROLES].sort(), COLOR_ROLES.filter((r) => r !== 'secondary').sort());
  const contrastRules = [
    'textPrimary', 'textSecondary', 'colourAsText', 'contrastText', 'darkAsText',
    'nonText', 'focusRing', 'borderStrong', 'borderSubtle', 'onBrandMuted',
  ].sort();
  for (const tier of ['standard', 'high-contrast', 'low-contrast']) {
    const defined = Object.entries(RULES[tier]).filter(([, v]) => typeof v === 'object').map(([k]) => k).sort();
    assert.deepEqual(defined, contrastRules, `${tier} is missing a rule`);
  }
});

test('every committed theme file passes the standard and is named by its id', () => {
  const dir = join(here, '..', '..', 'assets', 'themes');
  const files = readdirSync(dir).filter((f) => f.endsWith('.json') && f !== 'theme.schema.json');
  assert.ok(files.includes('mycorrhizal.json'));
  for (const f of files) {
    const t = JSON.parse(readFileSync(join(dir, f), 'utf8'));
    assert.equal(t.id, f.replace('.json', ''));
    const r = checkTheme(t);
    assert.equal(r.ok, true, `${f}: ${JSON.stringify(r.failures)}`);
  }
});

const themeFiles = () => {
  const dir = join(here, '..', '..', 'assets', 'themes');
  return readdirSync(dir)
    .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
    .map((f) => JSON.parse(readFileSync(join(dir, f), 'utf8')));
};

test('every shipped theme defines an eight-fill avatar palette in both modes', () => {
  for (const t of themeFiles()) {
    for (const mode of ['light', 'dark']) {
      assert.ok(Array.isArray(t[mode].avatar), `${t.id}.${mode}.avatar is missing`);
      assert.equal(t[mode].avatar.length, 8, `${t.id}.${mode}.avatar must have 8 fills`);
      for (const [i, fill] of t[mode].avatar.entries()) {
        assert.match(fill.main.hex, /^#[0-9A-F]{6}$/i, `${t.id}.${mode}.avatar[${i}].main`);
        assert.match(
          fill.contrastText.hex,
          /^#[0-9A-F]{6}$/i,
          `${t.id}.${mode}.avatar[${i}].contrastText`,
        );
      }
    }
  }
});

test('the everyday themes do not share an avatar palette', () => {
  const byId = Object.fromEntries(themeFiles().map((t) => [t.id, t]));
  const ids = ['mycorrhizal', 'graphite', 'professional'];
  for (const mode of ['light', 'dark']) {
    const signatures = ids.map((id) => JSON.stringify(byId[id][mode].avatar));
    assert.equal(new Set(signatures).size, ids.length, `${mode} avatar palettes are not distinct`);
  }
});

test('an avatar label under the tier floor fails the standard', () => {
  const t = load('pass-standard');
  t.light.avatar = Array.from({ length: 8 }, () => ({
    main: { hex: '#EEEEEE' },
    contrastText: { hex: '#FFFFFF' },
  }));
  const r = checkTheme(t);
  assert.equal(r.ok, false);
  assert.ok(
    r.failures.some((f) => f.pair === 'avatar[0].contrastText on avatar[0].main'),
    JSON.stringify(r.failures.map((f) => f.pair)),
  );
});

test('CLI accepts the documented assets/themes/*.json glob (schema file is skipped)', () => {
  const dir = join(here, '..', '..', 'assets', 'themes');
  const files = readdirSync(dir).filter((f) => f.endsWith('.json')).map((f) => join(dir, f));
  assert.ok(files.some((f) => f.endsWith('theme.schema.json')));
  const r = spawnSync(process.execPath, [join(here, 'standard.mjs'), ...files], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
});
