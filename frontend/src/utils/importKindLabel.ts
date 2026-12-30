import type { TFunction } from 'i18next';

// Labels for the import merge's tokens (issue #4427). An unknown token, from a
// newer server, gets the neutral "Other field" label.

// The label of an ImportAddedValue.kind.
export function importKindLabel(t: TFunction, kind: string): string {
  return t([`contacts.import.preview.kind.${kind}`, 'contacts.import.preview.kind.other']);
}

// The label of a not-carried field name. A passthrough property keeps its own
// name beside the label, since that is the only thing that identifies it.
export function notCarriedFieldLabel(t: TFunction, field: string): string {
  if (field === 'pronouns') return t('contacts.speakToAs.pronouns');
  if (field === 'grammatical_gender') return t('contacts.speakToAs.grammaticalGender');
  if (field.startsWith('card.')) return importKindLabel(t, 'card_metadata');
  if (field.startsWith('localizations')) return importKindLabel(t, 'localizations');
  const property = /^passthrough\.(vcard|jscontact)\.(.+)$/.exec(field);
  if (property) return `${importKindLabel(t, `${property[1]}_property`)} (${property[2]})`;
  return importKindLabel(t, field);
}
