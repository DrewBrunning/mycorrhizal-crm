// Tappable-field link building (T34): tel:/sms:/mailto: builders, the
// client-side safe-URL guard, and OnlineService/address -> link resolution.
import type { CardOnlineService, ContactAddress } from '../api/contacts';
import type { LinkFieldType } from '../api/linkFieldTypes';

export function buildTelLink(number: string): string {
  return `tel:${number}`;
}

export function buildSmsLink(number: string): string {
  return `sms:${number}`;
}

export function buildMailtoLink(email: string): string {
  return `mailto:${email}`;
}

// Client-side mirror of backend/middleware/validation.go's validateSafeURL.
// The backend's `safeurl` validator only ever sees the STORED template
// (e.g. "https://wa.me/{value}") — a template with a safe scheme can still
// produce an unsafe href once {value} is substituted with a handle at
// render time (or, for a raw passthrough OnlineService.URI/Card.Links
// entry, the value was never validated server-side as an href at all).
// This must run on every built/substituted/passthrough URL before it is
// used as an <a href>, not just on registry Protocol templates.
//
// Kept in sync with the backend by hand (frontend trap 4): if a scheme
// moves in/out of the blocklist here, validateSafeURL in
// backend/middleware/validation.go must change too.
export function isSafeUrlString(url: string): boolean {
  const raw = url.trim();
  if (raw === '') return true;
  const normalized = normalizeSchemeCheck(url);
  const colonIndex = normalized.indexOf(':');
  if (colonIndex > 0) {
    const scheme = normalized.slice(0, colonIndex);
    if (['javascript', 'data', 'vbscript', 'file'].includes(scheme)) {
      return false;
    }
  }
  return true;
}

// Client-side mirror of backend/middleware/validation.go's validateHTTPURL
// (T41): an allowlist, not a blocklist. For the fields whose value means "a
// web page" (a gift's product link, an agenda item's reference article, an
// external system's deep link, an Immich base URL) only http/https are
// accepted — everything else, including an unknown scheme (blob:, intent:,
// ms-msdt:, ...) and a value with no scheme at all, is rejected. An empty
// value is accepted (fields opt into `required` separately).
//
// Kept in sync with the backend by hand (frontend trap 4); the Go table in
// backend/middleware/validation_test.go's TestValidateStruct_HTTPURL and the
// unit tests in linkResolution.test.ts must mirror each other exactly.
export function isHttpUrlString(url: string): boolean {
  const raw = url.trim();
  if (raw === '') return true;
  const normalized = normalizeSchemeCheck(url);
  const colonIndex = normalized.indexOf(':');
  if (colonIndex <= 0) return false;
  const scheme = normalized.slice(0, colonIndex);
  return scheme === 'http' || scheme === 'https';
}

// normalizeSchemeCheck strips everything ≤ U+0020 (which defeats the
// java&Tab;script: obfuscation — the browser's URL parser drops those control
// characters before it reads the scheme, so a validator that keeps them is
// checking a different string than the browser) and lowercases the result,
// ready for a leading-scheme check. Shared by isSafeUrlString and
// isHttpUrlString so the two guards' normalization cannot drift, mirroring
// backend/middleware/validation.go's own shared normalizeSchemeURL.
function normalizeSchemeCheck(value: string): string {
  return Array.from(value)
    .filter((ch) => ch.charCodeAt(0) > 32)
    .join('')
    .toLowerCase();
}

// True when the value looks like an absolute URI ("scheme:...") rather
// than a bare handle/string — guards Card.Links/IMPP rendering against
// turning a non-URI value (e.g. a handle with no scheme) into a nonsense
// href. isSafeUrlString alone isn't sufficient for this: it accepts any
// value without a dangerous scheme, including plain text with none at all.
export function looksLikeAbsoluteUri(value: string): boolean {
  return /^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(value.trim());
}

// Issue #3941: a dotted host, a slash and a non-empty path. The slash is
// required so a dotted handle such as alice.bsky.social stays a handle.
const SCHEMELESS_URL_RE =
  // eslint-disable-next-line security/detect-unsafe-regex -- exact #3941 pattern shared with the backend and Android; the host label quantifiers are disjoint and inputs are short typed link values, not a ReDoS vector
  /^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\.[A-Za-z]{2,}\/\S+$/;

export function isSchemelessUrl(value: string): boolean {
  return SCHEMELESS_URL_RE.test(value.trim());
}

// Mirrors the backend and Android matcher alias table (#3869/#3870); keep all
// three copies in sync. Normalized alias -> normalized service-name token.
const LINK_TYPE_ALIASES: Record<string, string> = {
  bsky: 'bluesky',
  ig: 'instagram',
  'x.com': 'x',
  'twitter.com': 'twitter',
};

function normalizeLinkTypeName(value: string): string {
  return value.trim().toLowerCase().replace(/^@/, '');
}

function canonicalLinkTypeToken(value: string): string {
  const normalized = normalizeLinkTypeName(value);
  return LINK_TYPE_ALIASES[normalized] ?? normalized;
}

// Finds the user's LinkFieldType matching `service`: normalize both sides
// (trim, lowercase, strip one leading '@'), apply the fixed alias table, then
// compare the full name first and slash-separated segments second. An exact
// full-name match beats a segment match; ties within a tier go to the lowest
// position. Shared with the Android/backend matchers via
// testdata/link-type-matching.json.
export function matchLinkFieldType(
  service: string | undefined,
  types: LinkFieldType[],
): LinkFieldType | undefined {
  const target = canonicalLinkTypeToken(service ?? '');
  if (target === '') return undefined;

  let bestExact: LinkFieldType | undefined;
  let bestSegment: LinkFieldType | undefined;
  for (const candidate of types) {
    const rawFull = normalizeLinkTypeName(candidate.name);
    if (rawFull === '') continue;
    if (canonicalLinkTypeToken(candidate.name) === target) {
      if (!bestExact || candidate.position < bestExact.position) bestExact = candidate;
      continue;
    }
    if (rawFull.split('/').some((segment) => canonicalLinkTypeToken(segment) === target)) {
      if (!bestSegment || candidate.position < bestSegment.position) bestSegment = candidate;
    }
  }
  return bestExact ?? bestSegment;
}

// Resolves an OnlineService (SocialProfiles/OtherOnlineServices/IMPP,
// T34) to a tappable
// href, or null if it isn't resolvable:
//   1. A full URI is already a complete profile link — use it directly, and a
//      scheme-less URL becomes https://<trimmed uri>. Both win over a username
//      and need no link type.
//   2. Else, match `service` against the user's LinkFieldType registry; the
//      handle comes from `user` first, falling back to a bare (non-absolute)
//      `uri` only when `user` is empty. If the matched template contains the
//      {value} placeholder, substitute it.
//   3. Else null — the field is not tappable, only copyable.
// Every candidate href is passed through isSafeUrlString before being
// returned, regardless of which branch produced it.
export function resolveOnlineServiceLink(
  service: CardOnlineService,
  linkFieldTypes: LinkFieldType[],
): string | null {
  const uri = service.uri ?? '';
  if (uri.trim()) {
    if (looksLikeAbsoluteUri(uri)) {
      return isSafeUrlString(uri) ? uri : null;
    }
    if (isSchemelessUrl(uri)) {
      const trimmed = uri.trim();
      const candidate = `https://${trimmed.replace(/%(?![0-9A-Fa-f]{2})/g, '%25')}`;
      /* v8 ignore next -- https:// + a regex-matched host/path is always accepted by the blocklist-only isSafeUrlString */
      return isSafeUrlString(candidate) ? candidate : null;
    }
    // Non-absolute URI: only treat it as a bare handle when no user handle is
    // stored; isSafeUrlString alone would accept a handle with no scheme (e.g.
    // "alice@example.com") and render a bogus relative href.
    if ((service.user ?? '').trim()) return null;
  }

  let handle = (service.user ?? '').trim();
  if (!handle) handle = uri.trim();
  if (!handle) return null;

  const match = matchLinkFieldType(service.service, linkFieldTypes);
  if (!match?.protocol?.includes('{value}')) return null;

  // Social handles typed with a leading '@' represent the same account as the
  // bare handle (and templates like Threads' "@{value}" re-add it). Element's
  // Matrix ID "@alice:matrix.org" is itself the handle syntax, so a leading
  // '@' followed by a "local:server" ID is kept and encoded.
  const template = match.protocol;
  if (handle.startsWith('@') && (template.includes('@{value}') || !handle.includes(':'))) {
    handle = handle.slice(1);
  }

  // split/join rather than a single .replace(): a user-authored template may
  // reference {value} more than once (e.g. "…/{value}?ref={value}"), and
  // .replace(string, ...) only substitutes the first occurrence.
  const substituted = template.split('{value}').join(encodeURIComponent(handle));
  return isSafeUrlString(substituted) ? substituted : null;
}

// The single-line human-readable rendering of an address, shared by the
// display link's copy value and the map-search fallback query — reuses the
// same non-empty-parts join every other address renderer in this codebase
// uses (backend's FormatAddress, this file's own former duplicate). T79
// added the sub-street parts between street and city, matching the backend.
export function formatAddressLine(
  address: Pick<
    ContactAddress,
    'street' | 'pobox' | 'apartment' | 'floor' | 'city' | 'region' | 'postal' | 'country'
  >,
): string {
  return [
    address.street,
    address.pobox,
    address.apartment,
    address.floor,
    address.city,
    address.region,
    address.postal,
    address.country,
  ]
    .filter((part) => part?.trim())
    .join(', ');
}

// Builds the address -> map link (§7): a geo: URI when coordinates are
// present, else a web map search built from the formatted address. A web
// link (not app-scheme detection) degrades correctly on both platforms,
// since Apple/Google Maps register as handlers for their own web URLs via
// universal/app links — no UA-sniffing needed. Returns null when there is
// nothing to link to (no coordinates and no formattable parts).
export function buildAddressLink(address: ContactAddress): string | null {
  if (address.coordinates?.trim()) {
    return isSafeUrlString(address.coordinates) ? address.coordinates : null;
  }
  const formatted = formatAddressLine(address);
  if (!formatted) return null;
  return `https://maps.google.com/?q=${encodeURIComponent(formatted)}`;
}
