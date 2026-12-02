import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import * as standard from './standard.mjs';
import { AAA_BRAND_MIN, checkTheme, KEY_ROLES, MONOCHROMACY_MIN_DELTA_L, NON_TEXT_ROLES, RULES, TEXT_ROLES, VISION_MIN_DELTA } from './standard.mjs';
import { contrast, oklabDistance } from './color.mjs';
import { COLOR_ROLES, deriveTheme } from './derive.mjs';

// #3100: exported by standard.mjs once the selection grounds land (namespace
// read so this file still loads and the other cases still run before then).
const { SELECTED_DISTANCE_MIN, HOVER_DISTANCE_MIN, SELECTED_HOVER_DISTANCE_MIN } = standard;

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
  // #3099: <Surface variant="inset"> paints surface.sunken, so it is a checked ground.
  'fail-sunken-ground': ['light', 'text.secondary on surface.sunken'],
  // #3100: action.selected / action.hover are opaque grounds of their own.
  'fail-selected-ground': ['dark', 'primary.main as text on action.selected'],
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

test('a theme without a description fails the shape check', () => {
  const t = load('pass-standard');
  delete t.description;
  const r = checkTheme(t);
  assert.equal(r.ok, false);
  assert.ok(r.failures.some((f) => f.pair === 'schema: description is required'), JSON.stringify(r.failures));
});

test('breaking one value in a passing theme names the pair and ratio', () => {
  const t = load('pass-standard');
  t.light.text.secondary = { hex: '#C0C0C0' };
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.pair === 'text.secondary on background.default');
  assert.ok(f && f.ratio < 4.5 && f.required === '>=4.5' && f.mode === 'light');
});

test('surface.sunken carries every ground rule (#3099)', () => {
  const t = load('fail-sunken-ground');
  const f = checkTheme(t).failures.find((x) => x.pair === 'text.secondary on surface.sunken');
  assert.ok(f, JSON.stringify(checkTheme(t).failures.map((x) => [x.mode, x.pair])));
  assert.equal(f.mode, 'light');
  assert.equal(f.required, '>=4.5');
  assert.ok(f.ratio >= 4.35 && f.ratio < 4.45, `ratio ${f.ratio}`);
  // The other rule families reach the sunken ground too (a lone text.secondary row is not enough).
  const t2 = load('pass-standard');
  // border.strong's own colour (a mid tone): every pair collapses, border.strong to 1:1.
  // (text.primary's colour, #30271F, left border.strong at 3.94:1, so that rule never fired.)
  t2.light.surface.sunken = { hex: '#918368' };
  const pairs = checkTheme(t2).failures.filter((x) => x.mode === 'light').map((x) => x.pair);
  for (const p of [
    'text.primary on surface.sunken',
    'primary.main as text on surface.sunken',
    'warning.dark as text on surface.sunken',
    'secondary.main as element on surface.sunken',
    'focus.ring on surface.sunken',
    'border.strong on surface.sunken',
  ])
    assert.ok(pairs.includes(p), `${p} missing; got ${JSON.stringify(pairs)}`);
});

// #3100: selected and hovered rows paint opaque per-theme colours. Both are grounds
// (every ground rule except border.strong) and must stay visibly apart from the
// three grounds and from each other (OKLab distance floors).
const SELECTION = ['action.selected', 'action.hover'];

test('the selection distance floors are the documented constants (#3100)', () => {
  assert.equal(SELECTED_DISTANCE_MIN, 0.02);
  assert.equal(HOVER_DISTANCE_MIN, 0.01);
  assert.equal(SELECTED_HOVER_DISTANCE_MIN, 0.01);
});

test('an explicit action.selected that drops primary.main fails, naming the pair (#3100)', () => {
  const t = load('fail-selected-ground');
  // The fixture's grounds are fine; only the selected colour breaks the pair.
  assert.ok(contrast(t.dark.primary.main.hex, t.dark.background.paper.hex) >= 4.5);
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.mode === 'dark' && x.pair === 'primary.main as text on action.selected');
  assert.ok(f, JSON.stringify(r.failures.map((x) => [x.mode, x.pair])));
  assert.ok(f.ratio < 4.5 && f.required === '>=4.5', JSON.stringify(f));
});

test('both selection colours carry every ground rule except border.strong (#3100)', () => {
  const t = load('pass-standard');
  // text.primary's own colour as the ground: every contrast pair collapses.
  t.light.action = { selected: { hex: '#30271F' }, hover: { hex: '#30271F' } };
  const pairs = checkTheme(t).failures.filter((x) => x.mode === 'light').map((x) => x.pair);
  for (const g of SELECTION) {
    for (const p of [
      `text.primary on ${g}`,
      `text.secondary on ${g}`,
      ...TEXT_ROLES.flatMap((r) => [`${r}.main as text on ${g}`, `${r}.dark as text on ${g}`]),
      ...NON_TEXT_ROLES.map((r) => `${r}.main as element on ${g}`),
      `focus.ring on ${g}`,
    ])
      assert.ok(pairs.includes(p), `${p} missing; got ${JSON.stringify(pairs)}`);
    // Outlined fields do not sit inside selected rows (maintainer decision on #3100).
    assert.ok(!pairs.includes(`border.strong on ${g}`), `border.strong is checked on ${g}`);
  }
});

test('a selected colour 0.015 from a ground fails the 0.020 distance floor (#3100)', () => {
  const t = load('pass-standard');
  const sel = '#F5F0E5'; // background.default moved 0.015 in OKLab L
  const d = oklabDistance(sel, t.light.background.default.hex);
  assert.ok(d > 0.012 && d < 0.018, `fixture distance ${d}`);
  t.light.action = { selected: { hex: sel } };
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.pair === 'action.selected distance to background.default');
  assert.ok(f, JSON.stringify(r.failures.map((x) => [x.mode, x.pair])));
  assert.equal(f.mode, 'light');
  assert.ok(Math.abs(f.ratio - d) < 1e-9, `ratio ${f.ratio} is not the OKLab distance ${d}`);
  assert.equal(f.required, '>=0.02');
});

test('a hover colour under 0.010 from a ground fails (#3100)', () => {
  const t = load('pass-standard');
  // A valid selected colour (>= 0.024 from every dark ground), so only hover is at fault.
  t.dark.action = { selected: { hex: '#252017' }, hover: { hex: '#201C15' } };
  const d = oklabDistance('#201C15', t.dark.background.default.hex);
  assert.ok(d > 0.006 && d < 0.01, `fixture distance ${d}`);
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.pair === 'action.hover distance to background.default');
  assert.ok(f, JSON.stringify(r.failures.map((x) => [x.mode, x.pair])));
  assert.equal(f.mode, 'dark');
  assert.equal(f.required, '>=0.01');
  assert.ok(!r.failures.some((x) => x.pair.startsWith('action.selected distance to background')));
});

test('selected and hover closer than 0.010 to each other fail (#3100)', () => {
  const t = load('pass-standard');
  t.dark.action = { selected: { hex: '#252017' }, hover: { hex: '#262118' } };
  const d = oklabDistance('#252017', '#262118');
  assert.ok(d < 0.01, `fixture distance ${d}`);
  const r = checkTheme(t);
  const f = r.failures.find((x) => x.pair === 'action.selected distance to action.hover');
  assert.ok(f, JSON.stringify(r.failures.map((x) => [x.mode, x.pair])));
  assert.equal(f.mode, 'dark');
  assert.equal(f.required, '>=0.01');
});

test('every shipped theme derives selection colours that pass the standard (#3100)', () => {
  for (const t of themeFiles()) {
    const d = deriveTheme(t);
    for (const m of ['light', 'dark']) {
      for (const g of ['selected', 'hover'])
        assert.match(d[m].action?.[g]?.hex ?? '', /^#[0-9A-F]{6}$/, `${t.id}.${m}.action.${g} not derived`);
    }
    const r = checkTheme(t);
    assert.equal(r.ok, true, `${t.id}: ${JSON.stringify(r.failures)}`);
  }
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
  assert.deepEqual(schema.required.sort(), ['dark', 'description', 'group', 'id', 'label', 'light', 'sortOrder', 'tier']);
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
  const ids = ['mycorrhizal', 'inkcap', 'cornflower'];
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
