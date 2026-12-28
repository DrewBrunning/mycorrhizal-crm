import type { TFunction } from 'i18next';

// The merge preview, the import diff and the CSV column mapping all identify a
// contact field by the server's snake_case key. The server also sends an
// English label, so translate from the key and use that label only for a field
// this build does not know. contactFieldLabel.test.ts reads the server's own
// tables and fails when one of their fields is missing here.
const LABEL_KEYS: ReadonlyMap<string, string> = new Map([
  ['firstname', 'contacts.firstname'],
  ['lastname', 'contacts.lastname'],
  ['middle_name', 'contacts.middleName'],
  ['prefix', 'contacts.prefix'],
  ['suffix', 'contacts.suffix'],
  ['nickname', 'contacts.nickname'],
  ['gender', 'contacts.gender'],
  ['birthday', 'contacts.birthday'],
  ['anniversary', 'contacts.anniversary'],
  ['email', 'contacts.email'],
  ['email_label', 'contacts.import.fields.emailLabel'],
  ['phone', 'contacts.phone'],
  ['phone_label', 'contacts.import.fields.phoneLabel'],
  ['address_street', 'contacts.import.fields.addressStreet'],
  ['address_city', 'contacts.import.fields.addressCity'],
  ['address_region', 'contacts.import.fields.addressRegion'],
  ['address_postal', 'contacts.import.fields.addressPostal'],
  ['address_country', 'contacts.import.fields.addressCountry'],
  ['address_label', 'contacts.import.fields.addressLabel'],
  ['url', 'contacts.import.fields.url'],
  ['url_label', 'contacts.import.fields.urlLabel'],
  ['impp', 'contacts.import.fields.impp'],
  ['impp_label', 'contacts.import.fields.imppLabel'],
  ['organization', 'contacts.organization'],
  ['department', 'contacts.department'],
  ['job_title', 'contacts.jobTitle'],
  ['role', 'contacts.role'],
  ['how_we_met', 'contacts.howWeMet'],
  ['work_information', 'contacts.workInformation'],
  ['contact_information', 'bulk.field_contact_information'],
  ['circles', 'contacts.circles'],
  ['tags', 'contacts.tags'],
  ['target_closeness', 'targetCloseness.label'],
  ['cadence_policy', 'contactMerge.cadencePolicy'],
  ['data_decay_policy', 'contactMerge.dataDecayPolicy'],
]);

/** The translated name of a contact field, given the server's key for it. */
export function contactFieldLabel(t: TFunction, field: string, fallback: string = field): string {
  const key = LABEL_KEYS.get(field);
  return key ? t(key) : fallback;
}
