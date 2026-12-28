import { describe, expect, test } from 'vitest';
import en from './locales/en.json';
import es from './locales/es.json';
import fr from './locales/fr.json';
import it from './locales/it.json';
import nl from './locales/nl.json';

// Issue #4385: headings, labels and buttons are sentence case — "Overdue
// relationships", never "Overdue Relationships" (docs/android-app.md, "Design
// system"; the web app is held to the same rules). This is the web port of
// Android's SentenceCaseStringsTest and must apply the same rule. German is
// skipped because the language capitalises every noun.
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
  // "Web Push" is the name of the standard.
  'notificationHealth.channels.push': 'names the Web Push standard',
  'diagnostics.checks.notification_push': 'names the Web Push standard',
};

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

describe('locale strings are sentence case', () => {
  test.each(Object.entries({ en, es, fr, it, nl }))('%s has no Title Case strings', (_, locale) => {
    const offenders = leaves(locale)
      .filter(([key, value]) => !isException(key) && isTitleCase(value))
      .map(([key, value]) => `${key} = ${value}`);

    expect(offenders).toEqual([]);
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
