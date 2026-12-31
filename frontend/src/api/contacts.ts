// Contact-related API calls
import {
  API_BASE_URL,
  apiFetch,
  getAuthHeaders,
  getConditionalHeaders,
  parseErrorResponse,
} from './client';
import { isProjectedElementId } from './entities';
import type { TargetClosenessTier } from './targetCloseness';
import { withViewerTimezone } from './viewerTimezone';

export interface ContactValue {
  type: string;
  value: string;
  // Rich-field passthrough (T29): the flat editing shape only exposes
  // type+value, so pref/label/features/extra-contexts are carried alongside
  // and re-emitted on save rather than silently dropped (the same pattern
  // ContactAddress.passthrough uses for non-standard address components).
  pref?: number | null;
  label?: string;
  contexts?: string[];
  features?: string[];
}

export interface ContactAddress {
  type: string;
  // ADR 0025: the entry's neutral element ID (JSContact map key / vCard
  // PROP-ID), preserved through the editing round trip so a period can be
  // attached to this exact address.
  id?: string;
  // ADR 0025: editing convenience for the address's retention period. The UI
  // edits whole years; the wire carries the full PartialDate via crm.periods.
  periodStartYear?: string;
  periodEndYear?: string;
  street: string;
  city: string;
  region: string;
  postal: string;
  country: string;
  // Opaque ISO 3166-1 alpha-2 code (vCard CC). The editor has no field for it;
  // it is echoed back unchanged so an edit-and-save does not drop it (#3202).
  countryCode?: string;
  // Sub-street parts (T79, backend ticket 123): vCard ADR slots 1-2 (PO box /
  // extended address) plus RFC 9554's floor, the ones a person actually
  // types. The remaining kinds (room, building, block, district, number,
  // ...) have no flat slot and ride `passthrough` instead. Keep in sync with
  // backend/models/contact.go's ContactAddress.
  pobox?: string;
  apartment?: string;
  floor?: string;
  // passthrough preserves address components whose kind is not one of the
  // fields rendered above (room, building, district, landmark, etc.) so they
  // survive an edit-and-save cycle through the flat editing shape (T25).
  passthrough?: CardAddressComponent[];
  // Rich-field passthrough (T29): coordinates/timeZone/pref/full etc.
  // are carried alongside and re-emitted on save rather than dropped.
  coordinates?: string;
  sensitivity?: AddressSensitivity;
  timeZone?: string;
  pref?: number | null;
  full?: string;
}

// Contact is the flat shape every existing component (ContactDetailPage,
// AddContactDialog, ContactInformation, ContactHeader, ...) still consumes.
// The backend no longer speaks this shape on the wire -- see the
// toLegacyContact / toContactRecordInput adapter below, which is the
// temporary translation layer that lets those components keep working
// unmodified while the wire format underneath is the real nested card/crm
// shape. This shim (and this Contact type) goes away once every consumer
// is migrated to the nested model directly (see the frontend migration
// task list); do not add new features here that assume it's permanent.
export interface Contact {
  ID: number;
  // Contact.VCardUID -- surfaced for callers that need the stable UUID
  // rather than the numeric ID (e.g. RelationshipEdge.SourceID/TargetID,
  // api/relationshipEdges.ts). Already fetched server-side on every summary
  // response; just not previously exposed on this shape.
  uid?: string;
  firstname: string;
  lastname: string;
  nickname?: string;
  gender?: string;
  email?: string;
  phone?: string;
  birthday?: string;
  photo?: string;
  address?: string;
  how_we_met?: string;
  work_information?: string;
  contact_information?: string;
  // CRMEnvelope.Kind (T27): individual|pet|animal. Survives on the flat
  // shape solely for toContactRecordInput's flat->nested mapping.
  kind?: string;
  photo_thumbnail?: string;
  archived?: boolean;
  // Issue #173: whether the caller marked this contact as a favorite.
  is_favorite?: boolean;
  // Multi-valued vCard fields
  emails?: ContactValue[];
  phones?: ContactValue[];
  addresses?: ContactAddress[];
  urls?: ContactValue[];
  impps?: ContactValue[];
  // Structured name parts
  prefix?: string;
  middle_name?: string;
  suffix?: string;
  // Organizational fields
  organization?: string;
  department?: string;
  job_title?: string;
  role?: string;
  anniversary?: string;
}

// ---------------------------------------------------------------------------
// Nested wire types (mirror backend/openapi.yaml's Card/CRMEnvelope/
// ContactRecordInput/ContactRecordResponse schemas). Deliberately partial --
// only the fields the adapter below actually reads/writes are typed; the
// backend may send more (e.g. localizations, relatedTo) that this shim
// ignores rather than losing the app's ability to build if a field is
// missing here.
// ---------------------------------------------------------------------------

export interface NameComponent {
  kind:
    | 'title'
    | 'given'
    | 'given2'
    | 'surname'
    | 'surname2'
    | 'credential'
    | 'generation'
    | 'separator';
  value: string;
  phonetic?: string;
}

export interface CardName {
  components?: NameComponent[];
  full?: string;
  sortAs?: Record<string, string>;
  isOrdered?: boolean | null;
  defaultSeparator?: string;
  phoneticSystem?: string;
  phoneticScript?: string;
}

export interface CardNickname {
  id?: string;
  name: string;
  contexts?: string[];
  pref?: number | null;
}

export interface CardOrgUnit {
  name: string;
  sortAs?: string;
}

export interface CardOrganization {
  id?: string;
  name?: string;
  units?: CardOrgUnit[];
  sortAs?: string;
}

export interface CardTitle {
  id?: string;
  name: string;
  kind?: 'title' | 'role';
  organizationId?: string;
}

export interface CardEmail {
  id?: string;
  address: string;
  contexts?: string[];
  pref?: number | null;
  label?: string;
}

export interface CardPhone {
  id?: string;
  number: string;
  features?: string[];
  contexts?: string[];
  pref?: number | null;
  label?: string;
}

export interface CardOnlineService {
  id?: string;
  uri?: string;
  service?: string;
  user?: string;
  contexts?: string[];
  pref?: number | null;
  label?: string;
}

export interface CardResource {
  id?: string;
  uri: string;
  kind?: string;
  mediaType?: string;
  label?: string;
  contexts?: string[];
  pref?: number | null;
  listAs?: number | null;
}

// Mirrors backend contactmodel.Address.Sensitivity's oneof (normal|private|secret).
// Keep in sync by hand (frontend trap #4).
export type AddressSensitivity = 'normal' | 'private' | 'secret';

export interface CardAddressComponent {
  kind: string;
  value: string;
  phonetic?: string;
}

export interface CardAddress {
  id?: string;
  components?: CardAddressComponent[];
  countryCode?: string;
  coordinates?: string;
  // ADR 0031: normal|private|secret (absent = normal). Gates the geocode lookup.
  sensitivity?: AddressSensitivity;
  timeZone?: string;
  contexts?: string[];
  pref?: number | null;
  full?: string;
  isOrdered?: boolean | null;
  defaultSeparator?: string;
  phoneticSystem?: string;
  phoneticScript?: string;
}

export interface CardPartialDate {
  year?: number | null;
  month?: number | null;
  day?: number | null;
  calendarScale?: string;
}

export interface CardAnniversaryDate {
  partial?: CardPartialDate;
  timestamp?: string | null;
}

export interface CardAnniversary {
  id?: string;
  kind: 'birth' | 'death' | 'wedding';
  date: CardAnniversaryDate;
  place?: CardAddress;
}

export interface CardGrammaticalGender {
  id?: string;
  value: string;
  language?: string;
}

export interface CardPronouns {
  id?: string;
  pronouns: string;
  contexts?: string[];
  pref?: number | null;
}

export interface CardSpeakToAs {
  grammaticalGenders?: CardGrammaticalGender[];
  pronouns?: CardPronouns[];
}

export interface CardPersonalInfo {
  id?: string;
  kind: string;
  value: string;
  level?: string;
  listAs?: number | null;
  label?: string;
}

// CRM-side metadata for one Card.PersonalInfo entry (issue #1738), keyed by
// that entry's stable ID. Mirrors backend contactmodel.PersonalInfoMeta; it
// has no RFC home and is never projected into a Card.
export interface PersonalInfoMeta {
  confidence?: number | null;
  favorite?: boolean;
  last_confirmed?: string | null;
  notes?: string;
  sensitivity?: AddressSensitivity;
  source?: string;
}

export interface CardAuthor {
  name?: string;
  uri?: string;
}

export interface CardNote {
  id?: string;
  note: string;
  author?: CardAuthor;
  created?: { utc: string };
}

export interface CardLanguagePref {
  id?: string;
  language: string;
  contexts?: string[];
  pref?: number | null;
}

export interface CardRelation {
  target: string;
  relations?: string[];
}

export interface Card {
  uid?: string;
  kind?: string;
  language?: string;
  prodId?: string;
  created?: { utc: string };
  updated?: { utc: string };
  name?: CardName;
  nicknames?: CardNickname[];
  organizations?: CardOrganization[];
  titles?: CardTitle[];
  emails?: CardEmail[];
  phones?: CardPhone[];
  imppAddresses?: CardOnlineService[];
  socialProfiles?: CardOnlineService[];
  otherOnlineServices?: CardOnlineService[];
  addresses?: CardAddress[];
  anniversaries?: CardAnniversary[];
  speakToAs?: CardSpeakToAs;
  personalInfo?: CardPersonalInfo[];
  notes?: CardNote[];
  keywords?: string[];
  media?: CardResource[];
  calendars?: CardResource[];
  freeBusyUrls?: CardResource[];
  schedulingAddresses?: CardResource[];
  cryptoKeys?: CardResource[];
  directories?: CardResource[];
  links?: CardResource[];
  contactUris?: CardResource[];
  preferredLanguages?: CardLanguagePref[];
  relatedTo?: CardRelation[];
  members?: string[];
  localizations?: Record<string, unknown>;
}

// CRMEnvelope mirrors the backend's contactmodel.CRMEnvelope. kind is the
// envelope-side entity kind (individual|pet|animal, T27): it drives the
// household suggestion engine's pet/animal classification
// (services/household_service.go's classifyMember), so it must stay in sync
// with the backend's accepted tokens — there is no dynamic type-list endpoint
// (see CLAUDE.md frontend trap #4).
// ADR 0025: a CRM-only start/end period for a Card entry, attached by the
// entry's neutral element ID. Backend mirror: contactmodel.TemporalRange /
// EntryPeriod. No RFC 9553/9554/9555 home, so the file exports drop these by
// design (the CSV carries them).
export interface CardTemporalRange {
  start?: CardPartialDate;
  end?: CardPartialDate;
}

export interface CardEntryPeriod {
  kind: string;
  entry_id: string;
  range: CardTemporalRange;
}

export interface CRMEnvelope {
  kind?: string;
  how_we_met?: string;
  work_information?: string;
  contact_information?: string;
  periods?: CardEntryPeriod[];
  // Issue #1738: per-personalInfo-entry metadata (sensitivity, favorite,
  // notes, provenance), keyed by the entry's stable Card ID.
  personalInfoMeta?: Record<string, PersonalInfoMeta>;
  // Issue #515: the CRM's free-text gender field moved into the neutral
  // envelope (crm.gender) so it round-trips through the Record; the legacy
  // top-level `gender` sibling on the wire DTO remains for backward compat.
  gender?: string;
  // Issue #1733: the explicit "I see them all the time" flag. Responses carry
  // it only when true (absent reads as false). On a write, ABSENT keeps the
  // stored value (older clients that rebuild crm cannot clear it); true/false
  // sets it.
  ambient?: boolean;
  // Issue #1796/#1797: read-only through the contact PUT. Set it with
  // PUT/DELETE /contacts/:id/target-closeness (api/targetCloseness.ts), never
  // via toContactRecordInput -- the server ignores it there.
  target_closeness?: TargetClosenessTier;
}

export interface ContactRecordInput {
  gender?: string;
  card: Card;
  crm: CRMEnvelope;
}

export interface ContactRecordResponse {
  id: number;
  uid: string;
  etag: string;
  // Issue #591: monotonic per-row write counter, read-only. Always present.
  // The token a client echoes back in a conditional write (ADR 0006).
  revision: number;
  gender?: string;
  card: Card;
  crm: CRMEnvelope;
  photo?: string;
  photo_thumbnail?: string;
  archived?: boolean;
  is_favorite?: boolean;
  // ADR 0040: id of the chosen gallery image (a ContactImage id); omitted when none.
  main_image_id?: number;
}

// ContactSummaryDTO mirrors the backend's slim GET /contacts list
// projection exactly (models.ContactSummary) -- distinct from the legacy
// Contact shape above, which the adapter maps summaries down into. Hand-
// synced with the Go struct field for field (no dynamic schema endpoint
// exists anywhere in this codebase, per /CLAUDE.md frontend trap #4) --
// deliberately has no `circles` field: T108 removed it backend-side (it was
// never selected by the list query, and would have been the stale legacy
// flat column even if it had been), and the list's circle chips have always
// come from a separate useCircles() lookup, not this DTO.
export interface ContactSummaryDTO {
  id: number;
  uid: string;
  firstname: string;
  lastname: string;
  nickname: string;
  fn: string;
  primary_email: string;
  primary_phone: string;
  birthday: string;
  org: string;
  photo: string;
  // M6 (backend response-shape change): now a relative profile-picture URL
  // when the contact has a photo, and ABSENT on the wire when it has none —
  // hence optional here (CLAUDE.md frontend trap 8: a required TS field with
  // a backend omitempty is a crash waiting to happen). Consumers must guard
  // with `|| undefined` before handing it to an <img src>.
  photo_thumbnail?: string;
  archived: boolean;
  // Issue #173: required (not optional) — the backend always serializes it
  // (no omitempty) so the star icon can treat it as present.
  is_favorite: boolean;
  // Issue #591: monotonic per-row write counter, read-only, always present
  // (migration 000044 backfills every row).
  revision: number;
}

// ---------------------------------------------------------------------------
// Adapter: nested wire shape <-> legacy flat Contact shape.
// ---------------------------------------------------------------------------

export function nameComponentValue(
  components: NameComponent[] | undefined,
  kind: NameComponent['kind'],
): string | undefined {
  return components?.find((c) => c.kind === kind)?.value;
}

// #211: the one place a contact's full display name (title, given, nickname,
// middle, surname, generation) gets assembled -- both ContactHeader's visible
// h1 and ContactDetailPage's document.title call this, so they can't drift
// apart the way two independent derivations eventually would.
export function getContactDisplayName(record: Pick<ContactRecordResponse, 'card'>): string {
  const card = record.card || {};
  const prefix = nameComponentValue(card.name?.components, 'title');
  const firstname = nameComponentValue(card.name?.components, 'given') || '';
  const middleName = nameComponentValue(card.name?.components, 'given2');
  const lastname = nameComponentValue(card.name?.components, 'surname') || '';
  const suffix = nameComponentValue(card.name?.components, 'generation');
  const nickname = card.nicknames?.[0]?.name;

  const assembled = [
    prefix,
    firstname,
    nickname ? `"${nickname}"` : '',
    middleName,
    lastname,
    suffix,
  ]
    .map((part) => part?.trim())
    .filter(Boolean)
    .join(' ');
  // FN-only imports (issue #2913) carry name.full without components.
  return assembled || card.name?.full?.trim() || '';
}

// formatAnniversaryDate turns a CardAnniversaryDate into the ISO YYYY-MM-DD
// / year-less --MM-DD string convention used throughout this app for
// birthday/anniversary fields (never a full RFC3339 timestamp for a
// date-only field).
export function formatAnniversaryDate(date: CardAnniversaryDate | undefined): string | undefined {
  if (!date) return undefined;
  if (date.partial) {
    const { year, month, day } = date.partial;
    const mm = month != null ? String(month).padStart(2, '0') : undefined;
    const dd = day != null ? String(day).padStart(2, '0') : undefined;
    if (mm && dd) {
      return year != null ? `${String(year).padStart(4, '0')}-${mm}-${dd}` : `--${mm}-${dd}`;
    }
  }
  if (date.timestamp) {
    return date.timestamp.slice(0, 10);
  }
  return undefined;
}

// parseAnniversaryDate is formatAnniversaryDate's inverse: a
// YYYY-MM-DD or --MM-DD string into a CardAnniversaryDate.
export function parseAnniversaryDate(value: string): CardAnniversaryDate {
  const yearLess = /^--(\d{2})-(\d{2})$/.exec(value);
  if (yearLess) {
    return {
      partial: {
        month: parseInt(yearLess[1], 10),
        day: parseInt(yearLess[2], 10),
      },
    };
  }
  const full = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value);
  if (full) {
    return {
      partial: {
        year: parseInt(full[1], 10),
        month: parseInt(full[2], 10),
        day: parseInt(full[3], 10),
      },
    };
  }
  // Unparseable input: pass through as a raw timestamp rather than
  // dropping it silently, matching the backend's own degradation policy.
  return { timestamp: value };
}

// ---------------------------------------------------------------------------
// Per-concept Card <-> ContactValue/ContactAddress helpers. Shared by
// toLegacyContact/toContactRecordInput below AND by components that have
// migrated to reading/writing Card/CRMEnvelope directly (ContactInformation)
// -- a single source of truth for the mapping rules so a migrated
// component's edits can never drift from what the shim itself would produce.
// ---------------------------------------------------------------------------

export function cardEmailsToValues(emails: CardEmail[] | undefined): ContactValue[] {
  return (emails || []).map((e) => ({
    type: e.contexts?.[0] || '',
    value: e.address,
    pref: e.pref ?? undefined,
    label: e.label || undefined,
    contexts: e.contexts,
  }));
}
export function valuesToCardEmails(values: ContactValue[]): CardEmail[] {
  return values
    .filter((e) => e.value.trim())
    .map((e) => ({
      address: e.value,
      contexts: e.contexts?.length ? e.contexts : e.type ? [e.type] : undefined,
      pref: e.pref,
      label: e.label || undefined,
    }));
}

export function cardPhonesToValues(phones: CardPhone[] | undefined): ContactValue[] {
  return (phones || []).map((p) => ({
    type: p.features?.[0] || p.contexts?.[0] || '',
    value: p.number,
    pref: p.pref ?? undefined,
    label: p.label || undefined,
    contexts: p.contexts,
    features: p.features,
  }));
}
export function valuesToCardPhones(values: ContactValue[]): CardPhone[] {
  return values
    .filter((p) => p.value.trim())
    .map((p) => ({
      number: p.value,
      features: p.features?.length ? p.features : undefined,
      contexts: p.contexts?.length ? p.contexts : p.type ? [p.type] : undefined,
      pref: p.pref ?? undefined,
      label: p.label || undefined,
    }));
}

export function cardLinksToValues(links: CardResource[] | undefined): ContactValue[] {
  return (links || []).map((l) => ({
    type: l.contexts?.[0] || '',
    value: l.uri,
    pref: l.pref ?? undefined,
    label: l.label || undefined,
    contexts: l.contexts,
  }));
}
export function valuesToCardLinks(values: ContactValue[]): CardResource[] {
  return values
    .filter((u) => u.value.trim())
    .map((u) => ({
      uri: u.value,
      contexts: u.contexts?.length ? u.contexts : u.type ? [u.type] : undefined,
      pref: u.pref,
      label: u.label || undefined,
    }));
}

export function cardImppToValues(impps: CardOnlineService[] | undefined): ContactValue[] {
  return (impps || []).map((i) => ({
    type: i.contexts?.[0] || '',
    value: i.uri || '',
    pref: i.pref ?? undefined,
    label: i.label || undefined,
    contexts: i.contexts,
  }));
}
export function valuesToCardImpp(values: ContactValue[]): CardOnlineService[] {
  return values
    .filter((i) => i.value.trim())
    .map((i) => ({
      uri: i.value,
      contexts: i.contexts?.length ? i.contexts : i.type ? [i.type] : undefined,
      pref: i.pref,
      label: i.label || undefined,
    }));
}

// ---------------------------------------------------------------------------
// OnlineService helpers . Shared by SocialProfiles, OtherOnlineServices
// and the upgraded IMPP editor. The rich struct carries service/user/uri and
// full context/pref/label; only uri+service are surfaced as direct inputs —
// everything else is preserved through the round trip by the nested editors.
// ---------------------------------------------------------------------------

export interface OnlineServiceRow {
  id?: string;
  service: string;
  uri: string;
  user: string;
  label: string;
  contexts: string[];
  pref?: number | null;
}

export function onlineServicesToRows(
  services: CardOnlineService[] | undefined,
): OnlineServiceRow[] {
  return (services || []).map((s) => ({
    id: s.id,
    service: s.service || '',
    uri: s.uri || '',
    user: s.user || '',
    label: s.label || '',
    contexts: s.contexts || [],
    pref: s.pref,
  }));
}

export function rowsToOnlineServices(rows: OnlineServiceRow[]): CardOnlineService[] {
  return rows
    .filter((r) => r.uri.trim() || r.service.trim() || r.user.trim())
    .map((r) => ({
      id: r.id,
      uri: r.uri.trim() || undefined,
      service: r.service.trim() || undefined,
      user: r.user.trim() || undefined,
      label: r.label.trim() || undefined,
      contexts: r.contexts.length > 0 ? r.contexts : undefined,
      pref: r.pref,
    }));
}

// ctx2type (docs/adrs/0002-correspondence-table-locked-oracle.md), mirroring the Go
// contactmodel.ContextToTypeToken map. The neutral model's Contexts vocabulary
// is private/work; the flat shape this file's adapters produce — and the
// `contacts.types.*` i18n keys that render it — use home/work.
//
// T91: without this, an address imported from a vCard `ADR;TYPE=home` (which
// the importer correctly stores as `contexts: ["private"]`) rendered as the
// literal string "private", because no `contacts.types.private` key exists and
// i18next falls back to the raw token. The backend fix corrected the persisted
// flat column; the contact detail page reads the nested Card instead, so it
// needed the same translation here.
//
// The fall-through on a miss is load-bearing: Contexts is not a closed enum on
// the write side, so an unrecognized value is user data to show, not to blank.
const ADDRESS_CONTEXT_TO_TYPE: Record<string, string> = {
  private: 'home',
  work: 'work',
  billing: 'billing',
  delivery: 'delivery',
};

export function cardAddressesToValues(
  addresses: CardAddress[] | undefined,
  periods?: CardEntryPeriod[],
): ContactAddress[] {
  return (addresses || []).map((a) => {
    const comps = a.components || [];
    const find = (kind: string) => comps.find((c) => c.kind === kind)?.value || '';
    // Preserve components not mapped to the rendered fields so they survive
    // an edit-and-save round trip (T25). T79 added the three sub-street kinds
    // to the flat shape, so they no longer ride passthrough.
    const knownKinds = new Set([
      'name',
      'number',
      'locality',
      'region',
      'postcode',
      'country',
      'postOfficeBox',
      'apartment',
      'floor',
    ]);
    const passthrough = comps.filter((c) => !knownKinds.has(c.kind));
    const period = periods?.find((p) => p.kind === 'address' && p.entry_id === a.id);
    return {
      id: a.id,
      periodStartYear:
        period?.range?.start?.year != null ? String(period.range.start.year) : undefined,
      periodEndYear: period?.range?.end?.year != null ? String(period.range.end.year) : undefined,
      type: a.contexts?.[0] ? (ADDRESS_CONTEXT_TO_TYPE[a.contexts[0]] ?? a.contexts[0]) : '',
      street: find('name') || find('number'),
      city: find('locality'),
      region: find('region'),
      postal: find('postcode'),
      country: find('country') || a.countryCode || '',
      countryCode: a.countryCode,
      pobox: find('postOfficeBox') || undefined,
      apartment: find('apartment') || undefined,
      floor: find('floor') || undefined,
      passthrough: passthrough.length > 0 ? passthrough : undefined,
      coordinates: a.coordinates,
      sensitivity: a.sensitivity,
      timeZone: a.timeZone,
      pref: a.pref,
      full: a.full,
    };
  });
}
export function valuesToCardAddresses(values: ContactAddress[]): CardAddress[] {
  return values.filter(isNonEmptyAddress).map((a) => {
    const card = cardAddressFromFlat(a);
    return a.id ? { ...card, id: a.id } : card;
  });
}

// A client-assigned card element ID (ADR 0025): the JSContact map key / vCard
// PROP-ID a period references. crypto.randomUUID needs a secure context
// (https/localhost); the fallback keeps the editor usable elsewhere.
export function newCardEntryID(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `p-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

function isNonEmptyAddress(a: ContactAddress): boolean {
  return Boolean(
    a.street.trim() ||
      a.city.trim() ||
      a.region.trim() ||
      a.postal.trim() ||
      a.country.trim() ||
      a.pobox?.trim() ||
      a.apartment?.trim() ||
      a.floor?.trim(),
  );
}

// ADR 0025: the address editor's single save path. It converts the flat rows
// to Card.Addresses AND derives crm.periods from the same filtered set, so the
// two can never disagree about which rows exist. An address that carries a
// period but no ID (a freshly added row) gets a client-assigned UUID — the
// same identity a JSContact map key / vCard PROP-ID would carry — so the
// period has something stable to reference.
export function addressesToCardAndPeriods(values: ContactAddress[]): {
  addresses: CardAddress[];
  periods: CardEntryPeriod[];
} {
  const kept = values.filter(isNonEmptyAddress);
  const addresses = kept.map((a) => {
    const id = a.id ?? (a.periodStartYear || a.periodEndYear ? newCardEntryID() : undefined);
    const card = cardAddressFromFlat(a);
    return id ? { ...card, id } : card;
  });
  const periods: CardEntryPeriod[] = [];
  kept.forEach((a, i) => {
    const id = addresses[i].id;
    if (!id) return;
    const startYear = a.periodStartYear ? parseInt(a.periodStartYear, 10) : undefined;
    const endYear = a.periodEndYear ? parseInt(a.periodEndYear, 10) : undefined;
    if (startYear == null && endYear == null) return;
    periods.push({
      kind: 'address',
      entry_id: id,
      range: {
        ...(startYear != null ? { start: { year: startYear } } : {}),
        ...(endYear != null ? { end: { year: endYear } } : {}),
      },
    });
  });
  return { addresses, periods };
}

// upsertEntryPeriod replaces the (kind, entry_id) period with `range`, or
// removes it when `range` is undefined/empty. Every other period is preserved.
// It is the single write path the professional (organization/title) period
// editor uses, mirroring addressesToCardAndPeriods' derive-both-sides rule
// (ADR 0025).
export function upsertEntryPeriod(
  periods: CardEntryPeriod[] | undefined,
  kind: string,
  entryId: string,
  range: CardTemporalRange | undefined,
): CardEntryPeriod[] {
  const rest = (periods ?? []).filter((p) => !(p.kind === kind && p.entry_id === entryId));
  if (!range || (range.start == null && range.end == null)) return rest;
  return [...rest, { kind, entry_id: entryId, range }];
}

function cardAddressFromFlat(a: ContactAddress): CardAddress {
  const components: CardAddressComponent[] = [];
  if (a.street) components.push({ kind: 'name', value: a.street });
  if (a.pobox) components.push({ kind: 'postOfficeBox', value: a.pobox });
  if (a.apartment) components.push({ kind: 'apartment', value: a.apartment });
  if (a.floor) components.push({ kind: 'floor', value: a.floor });
  if (a.city) components.push({ kind: 'locality', value: a.city });
  if (a.region) components.push({ kind: 'region', value: a.region });
  if (a.postal) components.push({ kind: 'postcode', value: a.postal });
  if (a.country) components.push({ kind: 'country', value: a.country });
  if (a.passthrough) components.push(...a.passthrough);
  return {
    components,
    contexts: a.type ? [a.type] : undefined,
    countryCode: a.countryCode,
    coordinates: a.coordinates,
    sensitivity: a.sensitivity,
    timeZone: a.timeZone,
    pref: a.pref,
    full: a.full,
  };
}

export function getAnniversaryField(
  anniversaries: CardAnniversary[] | undefined,
  kind: 'birth' | 'wedding',
): string | undefined {
  return formatAnniversaryDate((anniversaries || []).find((a) => a.kind === kind)?.date);
}
// withAnniversary replaces the single entry of `kind` (if any) with one
// parsed from `value`, or drops it entirely when `value` is empty -- the
// other kind (birth vs. wedding) is left untouched.
export function withAnniversary(
  anniversaries: CardAnniversary[] | undefined,
  kind: 'birth' | 'wedding',
  value: string,
): CardAnniversary[] {
  const rest = (anniversaries || []).filter((a) => a.kind !== kind);
  return value ? [...rest, { kind, date: parseAnniversaryDate(value) }] : rest;
}

// Only the first organization/title entries are surfaced -- this app's UI
// (like the legacy Contact shape it grew from) only ever edits one
// organization and one title/role pair, even though the nested model
// supports arrays of both.
export function getOrganizationFields(organizations: CardOrganization[] | undefined): {
  organization?: string;
  department?: string;
} {
  const org = organizations?.[0];
  return { organization: org?.name, department: org?.units?.[0]?.name };
}
export function withOrganization(organization: string, department: string): CardOrganization[] {
  return organization
    ? [
        {
          name: organization,
          units: department ? [{ name: department }] : undefined,
        },
      ]
    : [];
}

// organizationEntry returns the first organization — the one the inline
// professional editor surfaces. It may carry an `id` a period references.
export function organizationEntry(
  organizations: CardOrganization[] | undefined,
): CardOrganization | undefined {
  return organizations?.[0];
}

// withDepartmentUnits edits only the first organization unit's name: a
// non-empty department replaces its name while preserving its properties and
// every later unit; a blank department removes only that first unit. Returns
// undefined when no units remain.
export function withDepartmentUnits(
  units: CardOrgUnit[] | undefined,
  department: string,
): CardOrgUnit[] | undefined {
  const list = units ?? [];
  if (!department) {
    const rest = list.slice(1);
    return rest.length > 0 ? rest : undefined;
  }
  return [{ ...(list[0] ?? {}), name: department }, ...list.slice(1)];
}

// withOrganizationEntry is the edit-path counterpart of withOrganization: it
// updates the first organization's name/department while PRESERVING that
// entry's element ID (and any unmodeled fields), so a period attached to it
// survives the edit (`withOrganization` minted a fresh object and dropped the
// ID — ADR 0025's prerequisite). Every organization beyond the first is left
// untouched. A blank name drops the first entry entirely, matching
// withOrganization's create semantics.
export function withOrganizationEntry(
  organizations: CardOrganization[] | undefined,
  organization: string,
  department: string,
): CardOrganization[] {
  const list = organizations ?? [];
  const rest = list.slice(1);
  if (!organization) return rest;
  const first = list[0] ?? {};
  return [
    {
      ...first,
      name: organization,
      units: withDepartmentUnits(first.units, department),
    },
    ...rest,
  ];
}

export function getTitleField(
  titles: CardTitle[] | undefined,
  kind: 'title' | 'role',
): string | undefined {
  if (kind === 'title') return titles?.find((t) => t.kind === 'title' || !t.kind)?.name;
  return titles?.find((t) => t.kind === 'role')?.name;
}
export function withTitles(jobTitle: string, role: string): CardTitle[] {
  const titles: CardTitle[] = [];
  if (jobTitle) titles.push({ name: jobTitle, kind: 'title' });
  if (role) titles.push({ name: role, kind: 'role' });
  return titles;
}

// titleEntry returns the entry the inline professional editor surfaces for
// `kind`: the `title` entry (or the first kind-less one, which reads as a job
// title) or the `role` entry. It may carry an `id` a period references.
export function titleEntry(
  titles: CardTitle[] | undefined,
  kind: 'title' | 'role',
): CardTitle | undefined {
  if (kind === 'title') return titles?.find((t) => t.kind === 'title' || !t.kind);
  return titles?.find((t) => t.kind === 'role');
}

// withTitleEntry is the edit-path counterpart of withTitles: it updates the
// matching entry's name while PRESERVING its element ID and organizationId, so
// a period attached to the title survives the edit. Other title entries (the
// other kind, or extra Card-only entries) are left untouched. A blank name
// drops the matching entry.
export function withTitleEntry(
  titles: CardTitle[] | undefined,
  name: string,
  kind: 'title' | 'role',
): CardTitle[] {
  const list = titles ?? [];
  const matches = (t: CardTitle) =>
    kind === 'title' ? t.kind === 'title' || !t.kind : t.kind === 'role';
  const index = list.findIndex(matches);
  if (!name) return index === -1 ? list : list.filter((_, i) => i !== index);
  if (index === -1) return [...list, { name, kind }];
  return list.map((t, i) => (i === index ? { ...t, name } : t));
}

// summaryToLegacyContact maps the slim GET /contacts list item shape down
// into the same flat Contact shape ContactsPage/DashboardPage etc. render.
export function summaryToLegacyContact(summary: ContactSummaryDTO): Contact {
  return {
    ID: summary.id,
    uid: summary.uid,
    firstname: summary.firstname,
    lastname: summary.lastname,
    nickname: summary.nickname || undefined,
    email: summary.primary_email || undefined,
    phone: summary.primary_phone || undefined,
    birthday: summary.birthday || undefined,
    photo: summary.photo || undefined,
    photo_thumbnail: summary.photo_thumbnail || undefined,
    organization: summary.org || undefined,
    archived: summary.archived,
    is_favorite: summary.is_favorite,
  };
}

// toContactRecordInput builds the nested request body from the flat
// form-data shape AddContactDialog/ContactDetailPage construct today.
export function toContactRecordInput(data: Partial<Contact>): ContactRecordInput {
  const nameComponents: NameComponent[] = [];
  if (data.prefix) nameComponents.push({ kind: 'title', value: data.prefix });
  if (data.firstname) nameComponents.push({ kind: 'given', value: data.firstname });
  if (data.middle_name) nameComponents.push({ kind: 'given2', value: data.middle_name });
  if (data.lastname) nameComponents.push({ kind: 'surname', value: data.lastname });
  if (data.suffix) nameComponents.push({ kind: 'generation', value: data.suffix });

  const emailValues =
    data.emails && data.emails.length > 0
      ? data.emails
      : data.email
        ? [{ type: '', value: data.email }]
        : [];
  const phoneValues =
    data.phones && data.phones.length > 0
      ? data.phones
      : data.phone
        ? [{ type: '', value: data.phone }]
        : [];
  const addressValues =
    data.addresses && data.addresses.length > 0
      ? data.addresses
      : data.address
        ? [
            {
              type: '',
              street: data.address,
              city: '',
              region: '',
              postal: '',
              country: '',
            },
          ]
        : [];

  const emails = valuesToCardEmails(emailValues);
  const phones = valuesToCardPhones(phoneValues);
  const links = valuesToCardLinks(data.urls || []);
  const imppAddresses = valuesToCardImpp(data.impps || []);
  const addresses = valuesToCardAddresses(addressValues);

  const anniversaries = withAnniversary(
    withAnniversary(undefined, 'birth', data.birthday || ''),
    'wedding',
    data.anniversary || '',
  );

  const organizations = withOrganization(data.organization || '', data.department || '');
  const titles = withTitles(data.job_title || '', data.role || '');

  return {
    gender: data.gender,
    card: {
      name: nameComponents.length > 0 ? { components: nameComponents } : undefined,
      nicknames: data.nickname ? [{ name: data.nickname }] : undefined,
      emails: emails.length > 0 ? emails : undefined,
      phones: phones.length > 0 ? phones : undefined,
      links: links.length > 0 ? links : undefined,
      imppAddresses: imppAddresses.length > 0 ? imppAddresses : undefined,
      addresses: addresses.length > 0 ? addresses : undefined,
      anniversaries: anniversaries.length > 0 ? anniversaries : undefined,
      organizations: organizations.length > 0 ? organizations : undefined,
      titles: titles.length > 0 ? titles : undefined,
    },
    crm: {
      kind: data.kind || undefined,
      how_we_met: data.how_we_met,
      work_information: data.work_information,
      contact_information: data.contact_information,
    },
  };
}

export interface Birthday {
  type: 'contact' | 'pet';
  name: string;
  birthday: string;
  photo_thumbnail?: string;
  contact_id: number;
  // Pet items only (issue #3839); absent on a contact item.
  kind?: 'pet';
  entity_id?: string;
  next_date?: string;
  age?: number;
}

export interface ContactsResponse {
  contacts: Contact[];
  // T17 cursor pagination: opaque resume token for the next page; empty when
  // there are no more rows. There is no total/page — cursor pagination gives
  // up the exact count on large tables.
  next_cursor: string;
  limit: number;
  // #2188: exact size of the filtered set; present only when the request set
  // includeTotal.
  total?: number;
  // T103: present only while ?has_contact_info=true — how many contacts
  // matched the other filters but were excluded by the contact-info
  // predicate, so the UI can disclose that rows are hidden.
  hidden_count?: number;
}

export interface GetContactsParams {
  // Opaque resume token returned as next_cursor by the previous page.
  cursor?: string;
  limit?: number;
  // #2188: rows to skip before the page starts (an alternative to cursor for
  // jumping to a page number; the server rejects both together).
  offset?: number;
  // #2188: ask the server for the exact filtered total (response.total).
  includeTotal?: boolean;
  search?: string;
  circle?: string;
  // Sort key (T73 / #1762): "updated_at" (default, the (updated_at, id)
  // cursor), "name" (the denormalized sort_name key, (sort_name, id) cursor),
  // or "created_at" (the (created_at, id) "recently added" cursor).
  sort?: 'updated_at' | 'name' | 'created_at';
  // Direction for the chosen sort's cursor order ("desc" default server-side).
  order?: 'asc' | 'desc';
  includeArchived?: boolean;
  archived?: boolean;
  // Issue #173: when true, only the caller's favorite contacts are returned.
  // Composes with every other filter.
  favorites?: boolean;
  // T103: when true, only contacts with at least one non-empty email, phone,
  // or URL are returned (the web Contacts page opts in by default). False and
  // absent both mean "show everything"; the server rejects any other value.
  hasContactInfo?: boolean;
}

// Get a page of contacts with filters, resumable via next_cursor (T17).
export async function getContacts(params: GetContactsParams): Promise<ContactsResponse> {
  const {
    cursor,
    limit = 25,
    offset,
    includeTotal,
    search = '',
    circle = '',
    sort,
    order,
    includeArchived,
    archived,
    favorites,
    hasContactInfo,
  } = params;

  const queryParams = new URLSearchParams({
    limit: limit.toString(),
  });

  if (cursor) queryParams.append('cursor', cursor);
  if (offset) queryParams.append('offset', offset.toString());
  if (includeTotal) queryParams.append('include_total', 'true');
  if (search) queryParams.append('search', search);
  if (circle) queryParams.append('circle', circle);
  if (sort) queryParams.append('sort', sort);
  if (order) queryParams.append('order', order);
  if (includeArchived) queryParams.append('include_archived', 'true');
  if (archived !== undefined) queryParams.append('archived', archived.toString());
  if (favorites !== undefined) queryParams.append('favorites', favorites.toString());
  if (hasContactInfo !== undefined)
    queryParams.append('has_contact_info', hasContactInfo.toString());

  const response = await apiFetch(`${API_BASE_URL}/contacts?${queryParams.toString()}`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data: {
    contacts: ContactSummaryDTO[];
    next_cursor: string;
    limit: number;
    total?: number;
    hidden_count?: number;
  } = await response.json();
  return {
    contacts: data.contacts.map(summaryToLegacyContact),
    next_cursor: data.next_cursor,
    limit: data.limit,
    total: data.total,
    hidden_count: data.hidden_count,
  };
}

// Issue #3255: the Contacts page's quick-filter totals for the current
// search/circle/archive scope. Each value is what GET /contacts would report
// as `total` with that pill's predicate applied.
export interface ContactCounts {
  all: number;
  favorites: number;
  has_contact_info: number;
}

export interface ContactCountsParams {
  search?: string;
  circle?: string;
  includeArchived?: boolean;
  archived?: boolean;
  includeSensitive?: boolean;
}

export async function getContactCounts(params: ContactCountsParams = {}): Promise<ContactCounts> {
  const { search = '', circle = '', includeArchived, archived, includeSensitive } = params;
  const queryParams = new URLSearchParams();
  if (search) queryParams.append('search', search);
  if (circle) queryParams.append('circle', circle);
  if (includeArchived) queryParams.append('include_archived', 'true');
  if (archived !== undefined) queryParams.append('archived', archived.toString());
  if (includeSensitive) queryParams.append('include_sensitive', 'true');

  const query = queryParams.toString();
  const response = await apiFetch(`${API_BASE_URL}/contacts/counts${query ? `?${query}` : ''}`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) {
    throw await parseErrorResponse(response);
  }
  return (await response.json()) as ContactCounts;
}

// getAllContacts follows next_cursor until the list is exhausted — the
// "pull everything" affordance callers like the activity/network pages and
// timeline editor need now that there is no page=1000 shortcut and no total
// to size a loop with.
export async function getAllContacts(
  params: Omit<GetContactsParams, 'cursor'> = {},
): Promise<Contact[]> {
  const contacts: Contact[] = [];
  let cursor: string | undefined;
  for (let guard = 0; guard < 100; guard++) {
    const page = await getContacts({ ...params, cursor });
    contacts.push(...page.contacts);
    cursor = page.next_cursor || undefined;
    if (!cursor) break;
  }
  return contacts;
}

// Each lookup puts its UIDs in the URL, and the proxy refuses a request line
// over 8 KiB, which about 170 UUIDs fill (issue #4491).
const UIDS_PER_LOOKUP = 100;

// Resolves a batch of Contact.VCardUID values to full Contact objects, via
// GET /contacts' ?vcard_uid= filter, one request per UIDS_PER_LOOKUP. Needed because
// RelationshipEdge.SourceID/TargetID (api/relationshipEdges.ts) are bare
// VCardUID strings with no nested contact data. includeArchived: true so an
// edge pointing at a since-archived contact still resolves instead of
// silently vanishing (GetContacts excludes archived by default).
export async function getContactsByUid(uids: string[]): Promise<Map<string, Contact>> {
  const wanted = uids.filter(Boolean);
  const map = new Map<string, Contact>();
  if (wanted.length === 0) return map;

  const lookUp = async (batch: string[]) => {
    const queryParams = new URLSearchParams({ include_archived: 'true' });
    batch.forEach((uid) => {
      queryParams.append('vcard_uid', uid);
    });

    const response = await apiFetch(`${API_BASE_URL}/contacts?${queryParams.toString()}`, {
      headers: getAuthHeaders(),
    });
    if (!response.ok) throw await parseErrorResponse(response);

    const data: { contacts: ContactSummaryDTO[] } = await response.json();
    for (const dto of data.contacts) {
      map.set(dto.uid, summaryToLegacyContact(dto));
    }
  };

  const batches: Promise<void>[] = [];
  for (let start = 0; start < wanted.length; start += UIDS_PER_LOOKUP) {
    batches.push(lookUp(wanted.slice(start, start + UIDS_PER_LOOKUP)));
  }
  await Promise.all(batches);
  return map;
}

// getContactRecord/updateContactRecord/createContactRecord read and write
// Card/CRMEnvelope directly. Every contact-editing component has migrated
// onto these -- toContactRecordInput
// (below) still exists for the e2e test fixtures' convenience, but nothing
// in the app itself round-trips a full record through the flat Contact shape
// anymore.
export async function getContactRecord(id: string | number): Promise<ContactRecordResponse> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// `revision` is the ContactRecordResponse.revision the edit started from; when
// given it is sent as `If-Match` (ADR 0008) so a write against a record that
// changed elsewhere is rejected with a 412 ApiError instead of silently
// overwriting it. Omitted, the write is unconditional (last-writer-wins).
// ADR 0043 decision 3: a primary entity link is projected into the record the
// server returns as an appended ORG/ADR entry whose element id is the reserved
// `ent-<linkId>`. It is read-time synthesis, never the contact's own value, so
// no request body the web client builds may carry it back (the server drops it
// too -- this is the client half of the echo-suppression pair).
export function stripProjectedEntries(input: ContactRecordInput): ContactRecordInput {
  const { organizations, addresses } = input.card;
  const ownOrgs = organizations?.filter((o) => !isProjectedElementId(o.id));
  const ownAdrs = addresses?.filter((a) => !isProjectedElementId(a.id));
  if (ownOrgs?.length === organizations?.length && ownAdrs?.length === addresses?.length) {
    return input;
  }
  return {
    ...input,
    card: {
      ...input.card,
      ...(organizations ? { organizations: ownOrgs } : {}),
      ...(addresses ? { addresses: ownAdrs } : {}),
    },
  };
}

export async function updateContactRecord(
  id: string | number,
  input: ContactRecordInput,
  revision?: number,
): Promise<ContactRecordResponse> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}`, {
    method: 'PUT',
    headers: getConditionalHeaders(revision),
    body: JSON.stringify(stripProjectedEntries(input)),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

export async function createContactRecord(
  input: ContactRecordInput,
): Promise<ContactRecordResponse> {
  const response = await apiFetch(`${API_BASE_URL}/contacts`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const result = await response.json();
  return result.contact || result;
}

// Delete contact
export async function deleteContact(id: string | number, revision?: number): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}`, {
    method: 'DELETE',
    headers: getConditionalHeaders(revision),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }
}

// Get contact profile picture
export async function getContactProfilePicture(
  id: string | number,
  thumbnail: boolean = false,
): Promise<Blob | null> {
  const url = thumbnail
    ? `${API_BASE_URL}/contacts/${id}/profile_picture?thumbnail=true`
    : `${API_BASE_URL}/contacts/${id}/profile_picture`;
  const response = await apiFetch(url);

  if (!response.ok) {
    return null;
  }

  return response.blob();
}

// Upload contact profile picture
export async function uploadProfilePicture(id: string | number, imageBlob: Blob): Promise<void> {
  const formData = new FormData();
  formData.append('photo', imageBlob, 'profile.jpg');

  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}/profile_picture`, {
    method: 'POST',
    body: formData,
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }
}

// Get all circles
export async function getCircles(): Promise<string[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/circles`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data = await response.json();
  // Backend returns array directly, not wrapped in object
  return Array.isArray(data) ? data : [];
}

// Temporary: reads legacy strings from the old flat Contact.Circles JSON
// column. Used by the T2 triage page during migration. Remove after migration.
export async function getLegacyCircles(): Promise<string[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/circles?legacy=true`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const data = await response.json();
  return Array.isArray(data) ? data : [];
}

// Temporary: filters contacts by a legacy flat-circle string. Used by the
// T2 triage page's member-add step. Remove after migration.
//
// Issue #4118: the server caps a page at 100 rows, so a single limit=500
// request silently dropped every contact past the first 100. Follow
// next_cursor until the list is exhausted (or fail the whole call if any page
// fails, so callers never act on a partial member list).
export async function getContactsByLegacyCircle(
  circle: string,
): Promise<{ contacts: Contact[]; total?: number }> {
  const contacts: Contact[] = [];
  let cursor = '';
  do {
    const queryParams = new URLSearchParams({
      limit: '100',
      circle_legacy: circle,
    });
    if (cursor) queryParams.append('cursor', cursor);
    const response = await apiFetch(`${API_BASE_URL}/contacts?${queryParams.toString()}`, {
      headers: getAuthHeaders(),
    });
    if (!response.ok) throw await parseErrorResponse(response);
    const data: { contacts?: Contact[]; next_cursor?: string } = await response.json();
    if (Array.isArray(data.contacts)) contacts.push(...data.contacts);
    cursor = data.next_cursor || '';
  } while (cursor);
  return { contacts, total: contacts.length };
}

// Get random contacts (returns 5 contacts). NOTE: unlike every other
// endpoint in this file, GetContactsRandom was deliberately left out of the
// nested-Card API migration on the backend (see
// docs/adrs/0001-neutral-hub-and-spoke-contact-model.md) -- it still serializes
// models.Contact's raw GORM struct directly, which is already the flat
// legacy shape (down to gorm.Model's untagged "ID" field matching this
// type's capital ID). Do NOT route this through toLegacyContact/
// ContactRecordResponse -- there is no card/crm nesting to unwrap here.
export async function getRandomContacts(): Promise<Contact[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/random`, {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data = await response.json();
  return data.contacts || [];
}

// Get upcoming birthdays (returns up to 10 birthdays for contacts)
export async function getUpcomingBirthdays(): Promise<Birthday[]> {
  const response = await apiFetch(withViewerTimezone(`${API_BASE_URL}/contacts/birthdays`), {
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  const data = await response.json();
  return data.birthdays || [];
}

// Archive a contact (deletes all reminders). Like GetContactsRandom above,
// ArchiveContact/UnarchiveContact were deliberately left out of the
// nested-Card API migration and still return models.Contact's raw flat
// JSON directly -- no toLegacyContact translation needed or correct here.
export async function archiveContact(id: string | number): Promise<Contact> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}/archive`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// Unarchive a contact
export async function unarchiveContact(id: string | number): Promise<Contact> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}/unarchive`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// Issue #173: favorite toggle. Same shape as archive/unarchive above — the
// backend returns models.Contact's raw flat JSON, and the endpoint fires
// hooks so the flip propagates through CardDAV sync and the ?since= feed.
export async function favoriteContact(id: string | number): Promise<Contact> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}/favorite`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}

// Unfavorite a contact
export async function unfavoriteContact(id: string | number): Promise<Contact> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${id}/unfavorite`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });

  if (!response.ok) {
    throw await parseErrorResponse(response);
  }

  return response.json();
}
