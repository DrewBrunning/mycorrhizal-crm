import { firstGrapheme, firstGraphemes } from './grapheme';

/** Number of fills every theme's avatar palette carries. */
export const AVATAR_PALETTE_SIZE = 8;

/**
 * Deterministic, stable palette slot for a person. Seed with the contact's
 * numeric id so the same person keeps their colour across lists, the dashboard
 * and the detail header, even after a rename. FNV-1a is enough here: this is a
 * visual distribution, not a security hash.
 */
export function avatarPaletteIndex(seed: string): number {
  let hash = 0x811c9dc5;
  for (let i = 0; i < seed.length; i++) {
    hash ^= seed.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0) % AVATAR_PALETTE_SIZE;
}

/**
 * Two initials for a person: the first letter of the given name and the last
 * word of the family name. Falls back to whichever side exists, then to empty
 * (MUI renders the photo alone). The first unit is a grapheme, not a UTF-16
 * code unit, so an emoji initial stays whole (monicahq/monica#8050).
 */
export function contactInitials(given = '', family = ''): string {
  const givenWords = given.trim().split(/\s+/).filter(Boolean);
  const familyWords = family.trim().split(/\s+/).filter(Boolean);
  const initials = firstGrapheme(givenWords[0] ?? '') + firstGrapheme(familyWords.at(-1) ?? '');
  return initials.toUpperCase();
}

/**
 * Initials for a single display name (the network graph's node label): first
 * and last word when there are two or more, otherwise up to two graphemes of
 * the one word.
 */
export function nameInitials(label: string): string {
  const words = label.trim().split(/\s+/).filter(Boolean);
  if (words.length >= 2) {
    return (firstGrapheme(words[0]) + firstGrapheme(words[words.length - 1])).toUpperCase();
  }
  return firstGraphemes(words[0] ?? '', 2).toUpperCase();
}
