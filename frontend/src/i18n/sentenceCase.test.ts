import { describe, expect, test } from 'vitest';
import en from './locales/en.json';
import es from './locales/es.json';
import fr from './locales/fr.json';
import it from './locales/it.json';
import nl from './locales/nl.json';

// Issue #4385: section headings, labels and buttons are sentence case —
// "Overdue relationships", never "Overdue Relationships" — and page titles are
// Title Case in English: "Circles & Tags", never "Circles & tags"
// (docs/android-app.md, "Design system"; the web app is held to the same
// rules). This is the web port of Android's SentenceCaseStringsTest and must
// apply the same rules. The other languages use sentence case for page titles
// too, and German is skipped because it capitalises every noun.
//
// The check is a heuristic over short, non-sentence strings: a word after the
// first that is a Capitalised Word is Title Case unless it is a proper noun or
// the key is a reviewed exception. A word that follows a sentence terminator
// (`.`, `?`, `!`, `:`) starts a new sentence and may be capitalised.

const properNouns = new Set([
  'Immich',
  'Paperless',
  'Seafile',
  'Nextcloud',
  'ownCloud',
  'GeoPulse',
  'Gotify',
  'Mycorrhizal',
  'Meerkat',
  'Monica',
  'Android',
  'Apple',
  'Go',
  // The file format name, like vCard.
  'Markdown',
]);

// key (or `prefix.*`) -> why it legitimately carries a capitalised word.
const exceptions: Record<string, string> = {
  // Abbreviation expansions: the initial letters are the acronym's name.
  'glossary.*': 'acronym expansions',
  'settings.theme.palette.names.*': 'theme proper names',
  'contacts.keywords.placeholder': 'names the Enter key',
  'errors.reason.auth_authorization_header_not_bearer': 'names the HTTP header and scheme',
  'contacts.addressFields.pobox': '"PO Box" is always written this way',
  // "Web Push" is the name of the standard.
  'notificationHealth.channels.push': 'names the Web Push standard',
  'diagnostics.checks.notification_push': 'names the Web Push standard',
};

// Page titles (the `<h1>` / document title) and the navigation labels that name
// a page. English only.
const pageTitles = new Set([
  'nav.audit',
  'nav.circlesTags',
  'nav.entities',
  'nav.sharedByMe',
  'nav.sharedWithMe',
  'nav.systemEvents',
  'nav.systemStatus',
  'audit.title',
  'circlesTags.title',
  'contactDetail.notFound',
  'contactShares.title',
  'deviceAuth.title',
  'entities.title',
  'globalSearch.pageTitle',
  'login.twoFactorTitle',
  'map.title',
  'network.title',
  'notFound.title',
  'prep.title',
  'settings.sections.contactFields.title',
  'settings.sections.privacy.title',
  'settings.sections.tracking.title',
  'standingShares.byMe.title',
  'standingShares.withMe.title',
  'systemEvents.title',
  'systemStatus.title',
  'triage.title',
  'users.title',
]);

// Words that stay lower case inside a Title Case page title.
const minorWords = new Set('a an and as at by for from in of on or the to with'.split(' '));

const capitalisedWord = /^[A-ZÀ-Ý][a-zà-ÿ]+[,:?!.]?$/;

function isTitleCase(value: string): boolean {
  const words = value.split(' ').filter((w) => w.trim() !== '');
  if (words.length < 2 || words.length > 7 || value.endsWith('.')) return false;
  let sentenceStart = true;
  for (const w of words) {
    const bare = w.replace(/[,:?!.]+$/, '');
    if (!sentenceStart && capitalisedWord.test(w) && !properNouns.has(bare)) return true;
    if (/^\p{L}/u.test(w)) sentenceStart = false;
    if (/[?!:.]$/.test(w)) sentenceStart = true;
  }
  return false;
}

// Every word but the minor ones starts with a capital (or is not a word: "&").
function isPageTitleCase(value: string): boolean {
  return value.split(' ').every((w, i) => (i > 0 && minorWords.has(w)) || !/^\p{Ll}/u.test(w));
}

function isException(key: string): boolean {
  return Object.keys(exceptions).some((e) =>
    e.endsWith('.*') ? key.startsWith(e.slice(0, -1)) : key === e,
  );
}

function leaves(node: object, prefix = ''): [string, string][] {
  return Object.entries(node).flatMap(([name, value]): [string, string][] => {
    const key = prefix ? `${prefix}.${name}` : name;
    return typeof value === 'string' ? [[key, value]] : leaves(value as object, key);
  });
}

const pageSources = import.meta.glob<string>('../*Page.tsx', {
  query: '?raw',
  import: 'default',
  eager: true,
});

describe('locale strings are sentence case', () => {
  test.each(Object.entries({ en, es, fr, it, nl }))('%s has no Title Case strings', (_, locale) => {
    const offenders = leaves(locale)
      .filter(([key]) => !isException(key) && !(locale === en && pageTitles.has(key)))
      .filter(([, value]) => isTitleCase(value))
      .map(([key, value]) => `${key} = ${value}`);

    expect(offenders).toEqual([]);
  });

  test('English page titles are Title Case', () => {
    const titles = leaves(en).filter(([key]) => pageTitles.has(key));

    expect(titles).toHaveLength(pageTitles.size);
    expect(titles.filter(([, value]) => !isPageTitleCase(value))).toEqual([]);
  });

  // A new page cannot skip the rule by not being listed above.
  test('every multi-word title a page sets is listed as a page title', () => {
    const english = new Map(leaves(en));
    const used = Object.values(pageSources).flatMap((source) =>
      [...source.matchAll(/(?:useDocumentTitle\(|<PageHeader\s+title=\{)t\('([^']+)'\)/g)].map(
        (match) => match[1],
      ),
    );

    expect(used).toContain('circlesTags.title');
    expect(used.filter((key) => english.get(key)?.includes(' ') && !pageTitles.has(key))).toEqual(
      [],
    );
  });

  test('the page-title rule keeps minor words lower case', () => {
    expect(isPageTitleCase('Circles & Tags')).toBe(true);
    expect(isPageTitleCase('Shared with Me')).toBe(true);
    expect(isPageTitleCase('Circles & tags')).toBe(false);
    expect(isPageTitleCase('Shared with me')).toBe(false);
  });

  test('the heuristic flags Title Case and spares sentence case', () => {
    expect(isTitleCase('Overdue Relationships')).toBe(true);
    expect(isTitleCase('Reasons to Reach Out')).toBe(true);
    expect(isTitleCase('Email – Type')).toBe(true);
    expect(isTitleCase('Overdue relationships')).toBe(false);
    expect(isTitleCase('Link a Paperless document')).toBe(false);
    expect(isTitleCase('No account? Create one')).toBe(false);
    expect(isTitleCase('Single')).toBe(false);
  });
});
