// Country picker data (#3204). Names come from Intl.DisplayNames (no bundled
// name data); the code list is the backend's ISO 3166-1 set, which the shared
// address-formats.json layouts are keyed by (a subset; others use the default).
import { ISO_COUNTRY_CODES } from './isoCountries';

export interface CountryOption {
  code: string;
  label: string;
  favourite: boolean;
}

const ALL_CODES: readonly string[] = ISO_COUNTRY_CODES;

const displayNames = new Map<string, Intl.DisplayNames | null>();

function namesFor(lang: string): Intl.DisplayNames | null {
  if (!displayNames.has(lang)) {
    try {
      displayNames.set(lang, new Intl.DisplayNames([lang], { type: 'region' }));
    } catch {
      displayNames.set(lang, null);
    }
  }
  return displayNames.get(lang) ?? null;
}

// Localized name for an ISO 3166-1 alpha-2 code; falls back to the code.
export function countryLabel(code: string, lang: string): string {
  try {
    return namesFor(lang)?.of(code) ?? code;
  } catch {
    return code;
  }
}

function fold(s: string): string {
  return s.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().trim();
}

// All codes sorted by localized name, with valid favourites first in their
// stored order. Unknown and duplicate favourites are ignored.
export function listCountryOptions(lang: string, favourites: readonly string[]): CountryOption[] {
  const known = new Set(ALL_CODES);
  const fav: string[] = [];
  for (const raw of favourites) {
    const code = raw.toUpperCase();
    if (known.has(code) && !fav.includes(code)) fav.push(code);
  }
  const favSet = new Set(fav);
  const toOption = (code: string, favourite: boolean): CountryOption => ({
    code,
    label: countryLabel(code, lang),
    favourite,
  });
  const rest = ALL_CODES.filter((c) => !favSet.has(c))
    .map((c) => toOption(c, false))
    .sort((a, b) => a.label.localeCompare(b.label, lang));
  return [...fav.map((c) => toOption(c, true)), ...rest];
}

// Matches the query against the localized name, the English name and the code,
// ignoring case and diacritics. An empty query keeps every option.
export function countryFilter(options: CountryOption[], query: string): CountryOption[] {
  const q = fold(query);
  if (!q) return options;
  return options.filter(
    (o) =>
      fold(o.label).includes(q) ||
      fold(countryLabel(o.code, 'en')).includes(q) ||
      o.code.toLowerCase() === q,
  );
}

const nameIndex = new Map<string, Map<string, string>>();

// Free text -> ISO code, by exact (folded) localized or English name; '' when
// nothing matches.
export function countryCodeForName(text: string, lang: string): string {
  const key = fold(text);
  if (!key) return '';
  let index = nameIndex.get(lang);
  if (!index) {
    index = new Map();
    for (const code of ALL_CODES) {
      for (const name of [countryLabel(code, 'en'), countryLabel(code, lang)]) {
        const f = fold(name);
        if (f && !index.has(f)) index.set(f, code);
      }
    }
    nameIndex.set(lang, index);
  }
  return index.get(key) ?? '';
}
