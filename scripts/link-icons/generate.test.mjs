import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import {
  ANDROID_PATH,
  generate,
  loadIconSet,
  prepareIconSet,
  SOURCE_PATH,
  WEB_PATH,
} from './generate.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const generator = join(here, 'generate.mjs');
const root = join(here, '..', '..');
const sourceText = readFileSync(join(root, SOURCE_PATH), 'utf8');
const source = loadIconSet(join(root, SOURCE_PATH));

// The closed set from #3879's table (the 53 icons plus the fallback entry, in
// table order). This literal is the oracle for the JSON:
// a name removed from, added to or moved in `assets/link-field-type-icons.json`
// fails here, and so does a missing icon name.
const ICON_NAMES = [
  'mdiMessageLock',
  'mdiFacebookMessenger',
  'mdiWhatsapp',
  'mdiSend',
  'mdiChatOutline',
  'mdiMatrix',
  'mdiSlack',
  'mdiTwitter',
  'mdiButterflyOutline',
  'mdiInstagram',
  'mdiAt',
  'mdiMusicNote',
  'mdiReddit',
  'mdiSpotify',
  'mdiTwitch',
  'mdiSteam',
  'mdiSnapchat',
  'mdiForumOutline',
  'mdiMessageOutline',
  'mdiMessageText',
  'mdiMastodon',
  'mdiFacebook',
  'mdiLinkedin',
  'mdiYoutube',
  'mdiGithub',
  'mdiGitlab',
  'mdiPinterest',
  'mdiSkype',
  'mdiMicrosoftTeams',
  'mdiVimeo',
  'mdiStackOverflow',
  'mdiPatreon',
  'mdiSoundcloud',
  'mdiWechat',
  'mdiRss',
  'mdiWeb',
  'mdiSinaWeibo',
  'mdiOdnoklassniki',
  'mdiQqchat',
  'mdiJabber',
  'mdiXmpp',
  'mdiGoogleHangouts',
  'mdiGmail',
  'mdiMicrosoftXbox',
  'mdiSonyPlaystation',
  'mdiNintendoSwitch',
  'mdiDeviantart',
  'mdiArtstation',
  'mdiDevTo',
  'mdiBitbucket',
  'mdiWordpress',
  'mdiWikipedia',
  'mdiGoodreads',
  'mdiLink',
];
const FALLBACK = 'mdiLink';

function tmpRoot(t, json = sourceText) {
  const dir = mkdtempSync(join(tmpdir(), 'link-icons-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  mkdirSync(join(dir, 'assets'), { recursive: true });
  writeFileSync(join(dir, SOURCE_PATH), json);
  return dir;
}

function cli(args) {
  return spawnSync(process.execPath, [generator, ...args], { encoding: 'utf8' });
}

// ---- the shared source JSON -------------------------------------------------

test('the JSON holds exactly the documented 53 icons plus the fallback in table order', () => {
  assert.deepEqual(Object.keys(source).sort(), ['fallback', 'icons']);
  assert.equal(source.fallback, FALLBACK);
  assert.deepEqual(Object.keys(source.icons), ICON_NAMES);
  assert.equal(new Set(ICON_NAMES).size, 54, '53 icons + the fallback entry');
});

// A JSON.parse-literal duplicate key would silently overwrite the earlier
// entry, so uniqueness is checked on the raw text.
test('each icon name appears exactly once in the JSON text', () => {
  for (const name of ICON_NAMES) {
    const occurrences = sourceText.split(`"${name}":`).length - 1;
    assert.equal(occurrences, 1, `${name} appears ${occurrences} times in ${SOURCE_PATH}`);
  }
});

test('every path is a non-empty 24x24 SVG path string', () => {
  for (const [name, path] of Object.entries(source.icons)) {
    assert.equal(typeof path, 'string', name);
    assert.ok(path.length > 0, `${name} has an empty path`);
    assert.equal(path, path.trim(), `${name} path has surrounding whitespace`);
    assert.match(path, /^[Mm]/, `${name} path does not start with a move command`);
  }
});

// ---- drift: committed artifacts match the generator -------------------------

for (const [target, rel] of [
  ['web', WEB_PATH],
  ['android', ANDROID_PATH],
]) {
  test(`${target} artifact is up to date (regenerate: node scripts/link-icons/generate.mjs --target ${target})`, () => {
    const out = generate(target, source);
    assert.deepEqual(Object.keys(out), [rel]);
    assert.equal(
      readFileSync(join(root, rel), 'utf8'),
      out[rel],
      `${rel} drifted — run: node scripts/link-icons/generate.mjs --target ${target}`
    );
  });
}

test('the CLI regenerates both targets into a fresh root byte-identical to the committed files', (t) => {
  for (const [target, rel] of [
    ['web', WEB_PATH],
    ['android', ANDROID_PATH],
  ]) {
    const dir = tmpRoot(t);
    const r = cli(['--target', target, '--root', dir]);
    assert.equal(r.status, 0, r.stderr);
    assert.equal(
      readFileSync(join(dir, rel), 'utf8'),
      readFileSync(join(root, rel), 'utf8'),
      `${rel} regenerated from ${SOURCE_PATH} differs from the committed file`
    );
  }
});

test('--check passes on a clean root and fails naming the drifted file', (t) => {
  const dir = tmpRoot(t);
  assert.equal(cli(['--target', 'web', '--root', dir]).status, 0, 'writes the artifact');
  assert.equal(cli(['--target', 'android', '--root', dir]).status, 0, 'writes the artifact');

  for (const [target, rel] of [
    ['web', WEB_PATH],
    ['android', ANDROID_PATH],
  ]) {
    assert.equal(cli(['--target', target, '--root', dir, '--check']).status, 0, `${rel} clean`);

    const abs = join(dir, rel);
    const committed = readFileSync(abs, 'utf8');
    writeFileSync(abs, `${committed}\n// hand edit\n`);
    const r = cli(['--target', target, '--root', dir, '--check']);
    assert.equal(r.status, 1, `${rel} hand edit must fail --check`);
    assert.match(r.stderr, new RegExp(`DRIFT ${rel.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`));
    writeFileSync(abs, committed);
  }
});

test('--check fails naming a missing artifact', (t) => {
  const dir = tmpRoot(t);
  const r = cli(['--target', 'android', '--root', dir, '--check']);
  assert.equal(r.status, 1);
  assert.match(r.stderr, /DRIFT .*MdiLinkIconPaths\.kt/);
});

// ---- generated web module ----------------------------------------------------

test('the web module exports the paths, fallback name and names, with a generated header', () => {
  const ts = generate('web', source)[WEB_PATH];
  assert.match(ts, /^\/\/ Generated by scripts\/link-icons\/generate\.mjs from assets\/link-field-type-icons\.json — do not hand-edit\.|^\/\/ Generated by scripts\/link-icons\/generate\.mjs from assets\/link-field-type-icons\.json -- do not hand-edit\./);
  assert.match(ts, /export const LINK_FIELD_TYPE_ICON_FALLBACK_NAME = 'mdiLink';/);
  assert.match(ts, /export const LINK_FIELD_TYPE_ICON_PATHS: Record<string, string> = \{/);
  assert.match(
    ts,
    /export const LINK_FIELD_TYPE_ICON_NAMES: readonly string\[\] = Object\.keys\(\n  LINK_FIELD_TYPE_ICON_PATHS,\n\);/
  );

  const keys = [...ts.matchAll(/^ {2}(\w+):/gm)].map((m) => m[1]);
  assert.deepEqual(keys, ICON_NAMES, 'exported keys must be the table in order');
});

test('long web entries wrap like biome formats them', () => {
  const ts = generate('web', source)[WEB_PATH];
  const long = Object.entries(source.icons).find(
    ([name, path]) => `  ${name}: '${path}',`.length > 100
  );
  assert.ok(long, 'fixture has no entry over biome lineWidth 100');
  assert.ok(
    ts.includes(`\n  ${long[0]}:\n    '`),
    `${long[0]} (>100 columns on one line) must place its value on the next line`
  );
});

test('the web paths round-trip through the emitted TypeScript literals', () => {
  const ts = generate('web', source)[WEB_PATH];
  const body = ts.match(/LINK_FIELD_TYPE_ICON_PATHS: Record<string, string> = (\{[\s\S]*?\n\});/);
  assert.ok(body, 'PATHS object literal missing');
  const decoded = runInNewContext(`(${body[1]})`);
  // Spread out of the vm realm so strict deep-equal compares plain values.
  assert.deepEqual({ ...decoded }, source.icons);
});

test('free-text icon names and paths are escaped into valid TypeScript literals', () => {
  const tricky = "md'i\\con\nline";
  const set = {
    fallback: 'mdiLink',
    icons: { 'md-i$name': tricky, mdiLink: "M0 0L1 1'\\\u2028" },
  };
  const ts = generate('web', set)[WEB_PATH];
  const body = ts.match(/LINK_FIELD_TYPE_ICON_PATHS: Record<string, string> = (\{[\s\S]*?\n\});/);
  assert.ok(body, 'PATHS object literal missing');
  assert.deepEqual({ ...runInNewContext(`(${body[1]})`) }, set.icons);
});

// ---- generated Android table ------------------------------------------------

test('the Android table is an internal object carrying the fallback, paths and names', () => {
  const kt = generate('android', source)[ANDROID_PATH];
  assert.match(
    kt,
    /^\/\/ Generated by scripts\/link-icons\/generate\.mjs from assets\/link-field-type-icons\.json -- do not hand-edit\.\n/
  );
  assert.match(kt, /\npackage com\.mycorrhizal\.crm\.ui\.icons\n/);
  assert.match(kt, /\ninternal object MdiLinkIconPaths \{\n/);
  assert.match(kt, /\n {4}const val FALLBACK = "mdiLink"\n/);
  assert.match(kt, /\n {4}val PATHS: Map<String, String> =\n {8}mapOf\(\n/);
  assert.match(kt, /\n {4}val NAMES: List<String> = PATHS\.keys\.toList\(\)\n\}/);

  const entries = [
    ...kt.matchAll(
      /^ {12}"((?:[^"\\]|\\.)*)" to(?: "((?:[^"\\]|\\.)*)"|\n {16}"((?:[^"\\]|\\.)*)"),?$/gm
    ),
  ];
  assert.deepEqual(
    entries.map((m) => m[1]),
    ICON_NAMES,
    'table entries must be the documented set in order'
  );
  // The project's ktlint style forbids trailing commas.
  assert.doesNotMatch(kt, /,\n {8}\)/);
  assert.match(kt, /"mdiLink" to(?:\n {16}| )"(?:[^"\\]|\\.)*"\n {8}\)\n/);
});

test('long Android entries wrap after `to` so the line fits ktlint 120 columns', () => {
  const fitsPath = `M${'0'.repeat(90)}Z`;
  const fitsLine = `            "mdiLong" to "${fitsPath}",`;
  assert.equal(fitsLine.length, 120);
  const fitKt = generate('android', {
    fallback: 'mdiLink',
    icons: { mdiLong: fitsPath, mdiLink: 'M0 0Z' },
  })[ANDROID_PATH];
  assert.ok(fitKt.includes(`${fitsLine}\n`), 'a 120-column entry stays on one line');

  const overPath = `M${'0'.repeat(91)}Z`;
  const overKt = generate('android', {
    fallback: 'mdiLink',
    icons: { mdiLong: overPath, mdiLink: 'M0 0Z' },
  })[ANDROID_PATH];
  assert.ok(
    overKt.includes(`            "mdiLong" to\n                "${overPath}",`),
    'a 121-column entry breaks after `to`, value indented 16'
  );
});

test('the Android paths round-trip through the emitted Kotlin string literals', () => {
  const tricky = 'M0 0"A\\B$C\nD';
  const set = {
    fallback: 'mdiLink',
    icons: { 'md"i$x': tricky, mdiLink: 'M1 1Z' },
  };
  const kt = generate('android', set)[ANDROID_PATH];
  const pairs = [
    ...kt.matchAll(
      /^ {12}"((?:[^"\\]|\\.)*)" to(?: "((?:[^"\\]|\\.)*)"|\n {16}"((?:[^"\\]|\\.)*)"),?$/gm
    ),
  ];
  const unescape = (lit) =>
    lit.replace(/\\(.)/g, (_, c) => ({ n: '\n', r: '\r', t: '\t', '"': '"', $: '$', '\\': '\\' })[c] ?? c);
  assert.deepEqual(
    Object.fromEntries(pairs.map((m) => [unescape(m[1]), unescape(m[2] ?? m[3])])),
    set.icons
  );
});

// ---- validation --------------------------------------------------------------

test('an icon set whose fallback is not one of its entries is refused', () => {
  assert.throws(
    () => generate('web', { fallback: 'mdiMissing', icons: { mdiLink: 'M0 0Z' } }),
    /fallback "mdiMissing" is not one of the icons/
  );
});

test('a blank or missing path is refused, naming the icon', () => {
  assert.throws(
    () => prepareIconSet({ fallback: 'mdiLink', icons: { mdiLink: 'M0 0Z', mdiBroken: '  ' } }),
    /icon "mdiBroken" has no path/
  );
  assert.throws(
    () => prepareIconSet({ fallback: 'mdiLink', icons: { mdiLink: 42 } }),
    /icon "mdiLink" has no path/
  );
});

test('an empty icon table is refused', () => {
  assert.throws(
    () => prepareIconSet({ fallback: 'mdiLink', icons: {} }),
    /"icons" has no icons/
  );
  assert.throws(() => prepareIconSet({ fallback: 'mdiLink' }), /"icons" must be an object/);
  assert.throws(
    () => prepareIconSet({ fallback: 'mdiLink', icons: ['mdiLink'] }),
    /"icons" must be an object/
  );
});

test('unknown target is an error', () => {
  assert.throws(() => generate('ios', source), /unknown target "ios" \(web\|android\)/);
});
