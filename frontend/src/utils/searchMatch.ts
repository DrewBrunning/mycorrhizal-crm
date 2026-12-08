import type { TFunction } from 'i18next';

// Hand-maintained mirror of the backend's SearchContactHit.matched_on enum
// (openapi.yaml; frontend trap #4). The keys are literal so keyUsage sees them. A token
// the backend adds later is ignored here until it gets a label.
export const MATCH_FIELD_KEYS = {
  name: 'globalSearch.matchedField.name',
  organization: 'globalSearch.matchedField.organization',
  email: 'globalSearch.matchedField.email',
  phone: 'globalSearch.matchedField.phone',
  address: 'globalSearch.matchedField.address',
} as const;

type MatchField = keyof typeof MATCH_FIELD_KEYS;

const isMatchField = (v: string): v is MatchField => Object.hasOwn(MATCH_FIELD_KEYS, v);

/**
 * "Matches: email, phone" for a search hit (issue #2744), or undefined when there is nothing
 * worth saying: `matched_on` absent or empty, or only `name` (the visible title is the reason;
 * entities always report just `["name"]`).
 */
export function matchReason(t: TFunction, matchedOn: readonly string[] | undefined) {
  const known = (matchedOn ?? []).filter(isMatchField);
  if (known.length === 0 || known.every((f) => f === 'name')) return undefined;
  return t('globalSearch.matchedOn', {
    fields: known.map((f) => t(MATCH_FIELD_KEYS[f])).join(', '),
  });
}

/** The custom-field slice of a search hit (issue #3158); every field is optional (old servers). */
export interface CustomFieldMatch {
  matched_on?: readonly string[];
  matched_field?: string;
  matched_field_sensitivity?: 'normal' | 'private';
  excerpt?: string;
}

/**
 * "Matched in School: Hogwarts" for a custom-field hit (issue #3158), or undefined when the hit
 * names no field. A private match is label-only: the excerpt is ignored even if a server sent
 * one, so a value can never render for a private field. The text is returned as a plain string
 * (React escapes it), never HTML.
 */
export function customFieldReason(t: TFunction, hit: CustomFieldMatch) {
  const field = hit.matched_field;
  if (!field) return undefined;
  if (hit.matched_field_sensitivity === 'private') {
    return t('globalSearch.matchedCustomFieldPrivate', { field });
  }
  if (hit.excerpt) return t('globalSearch.matchedCustomField', { field, excerpt: hit.excerpt });
  return t('globalSearch.matchedCustomFieldLabelOnly', { field });
}

/** The full "why did this match" line: built-in fields, then the custom field, joined by " · ". */
export function hitReason(t: TFunction, hit: CustomFieldMatch) {
  const parts = [matchReason(t, hit.matched_on), customFieldReason(t, hit)].filter(Boolean);
  return parts.length ? parts.join(' · ') : undefined;
}
