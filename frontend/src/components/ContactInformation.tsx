import { mdiNoteMultipleOutline } from '@mdi/js';
import BadgeIcon from '@mui/icons-material/Badge';
import CakeIcon from '@mui/icons-material/Cake';
import ChatIcon from '@mui/icons-material/Chat';
import EmailIcon from '@mui/icons-material/Email';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import HomeIcon from '@mui/icons-material/Home';
import LanguageIcon from '@mui/icons-material/Language';
import LockOutlinedIcon from '@mui/icons-material/LockOutlined';
import PeopleIcon from '@mui/icons-material/People';
import PersonOutlineIcon from '@mui/icons-material/PersonOutlined';
import PhoneIcon from '@mui/icons-material/Phone';
import SmsOutlinedIcon from '@mui/icons-material/SmsOutlined';
import StarIcon from '@mui/icons-material/Star';
import {
  Box,
  Button,
  Card,
  CardContent,
  Collapse,
  Divider,
  IconButton,
  Stack,
  SvgIcon,
  Tooltip,
  Typography,
} from '@mui/material';
import { type ReactNode, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  addressesToCardAndPeriods,
  type CardLanguagePref,
  type Card as CardModel,
  type CardNote,
  type CardOnlineService,
  type CardSpeakToAs,
  type ContactAddress,
  type ContactValue,
  type CRMEnvelope,
  cardAddressesToValues,
  cardEmailsToValues,
  cardLinksToValues,
  cardPhonesToValues,
  getAnniversaryField,
  valuesToCardEmails,
  valuesToCardLinks,
  valuesToCardPhones,
} from '../api/contacts';
import { type ContactEntityLink, isProjectedElementId } from '../api/entities';
import type { FieldDefinition } from '../api/fieldDefinitions';
import { type ContactFieldKey, GENDER_OPTIONS, resolveEnabledFields } from '../contactFields';
import { hasVisibleFields } from '../contactSectionVisibility';
import { useDateFormat } from '../DateFormatProvider';
import { useLinkFieldTypes } from '../hooks/useLinkFieldTypes';
import { resolveLinkFieldTypeIcon } from '../linkFieldTypeIcons';
import { formatAddressDisplay } from '../utils/addressLayout';
import { looksLikeEmail } from '../utils/emailFormat';
import { humanizeToken } from '../utils/humanizeToken';
import {
  buildAddressLink,
  buildMailtoLink,
  buildSmsLink,
  buildTelLink,
  isSafeUrlString,
  looksLikeAbsoluteUri,
  matchLinkFieldType,
  resolveOnlineServiceLink,
} from '../utils/linkResolution';
import { usePhoneFormatter } from '../utils/phoneFormat';
import AddressFields from './AddressFields';
import CardNotesEditor from './CardNotesEditor';
import ContactFieldToolbar from './ContactFieldToolbar';
import CopyButton from './CopyButton';
import CustomFieldGroups from './CustomFieldGroups';
import EditableArrayField from './EditableArrayField';
import EditableField from './EditableField';
import FormattedDate from './FormattedDate';
import ImportedResourcesSection, { hasImportedResources } from './ImportedResourcesSection';
import KeywordsEditor from './KeywordsEditor';
import LoadError from './LoadError';
import MultiValueField from './MultiValueField';
import OnlineServiceEditor from './OnlineServiceEditor';
import PreferredLanguagesEditor from './PreferredLanguagesEditor';
import ProjectedFromChip from './ProjectedFromChip';
import RelatedToMembersSection, { hasRelatedToOrMembers } from './RelatedToMembersSection';
import SpeakToAsEditor from './SpeakToAsEditor';

interface ContactInformationProps {
  // The saved contact's id -- the address editor's geocode action needs it.
  contactId?: number;
  card: CardModel;
  crm: CRMEnvelope;
  gender?: string;
  editingField: string | null;
  editValue: string;
  validationError: string;
  onEditStart: (field: string, value: string) => void;
  onEditCancel: () => void;
  onEditSave: (field: string) => void;
  onEditValueChange: (value: string) => void;
  // crmPatch is optional and only used by fields whose edit also touches the
  // CRM envelope (ADR 0025 address periods); every other caller passes card
  // fields alone and the envelope is echoed back unchanged.
  onUpdateCard: (patch: Partial<CardModel>, crmPatch?: Partial<CRMEnvelope>) => Promise<void>;
  enabledFields?: Set<ContactFieldKey>;
  // Issue #1997: the enabled fields hide-empty mode is currently suppressing
  // (what the "Add a field" menu offers), how to reveal one, and how to open
  // the per-contact "Customize fields" dialog. All optional: without them the
  // card renders exactly as before.
  hiddenEmptyFields?: ContactFieldKey[];
  onRevealField?: (key: ContactFieldKey) => void;
  onCustomizeFields?: () => void;
  // Custom fields (v2, T6/T7)
  fieldDefinitions?: FieldDefinition[];
  fieldValuesByDefinition?: Map<string, unknown>;
  onSaveFieldValue?: (definitionId: string, value: unknown) => Promise<void>;
  // False until this contact's values have loaded: no edit controls (#4372).
  fieldValuesLoaded?: boolean;
  // Set when that load failed; shown with a Retry.
  fieldValuesError?: string | null;
  onRetryFieldValues?: () => void;
  // Issue #2301 (ADR 0043): the contact's entity links. A primary place link is
  // projected into card.addresses as an `ent-<linkId>` entry; it is shown below
  // the editable addresses with a "from <entity>" chip and never edited here.
  entityLinks?: ContactEntityLink[];
}

const iconSx = { mr: 1, color: 'text.secondary', fontSize: '1.2rem' };
const cloneValues = <T extends object>(v: T[]): T[] => v.map((x) => ({ ...x }));

// Small section headings for the General Info tab, matching the caption-style
// group labels the header uses for circles/tags.
// T74: always spans both of Level 1's grid columns at lg+ -- a heading
// belongs above the fields it introduces, not squeezed into one column
// beside them. Harmless below lg, where the parent isn't a grid.
const SectionHeading = ({ label }: { label: string }) => (
  <Box sx={{ pt: 1, gridColumn: { lg: '1 / -1' } }}>
    <Typography
      variant="overline"
      sx={{
        color: 'text.secondary',
        letterSpacing: 0.08,
        fontSize: '0.72rem',
      }}
    >
      {label}
    </Typography>
    <Divider sx={{ mt: 0.5 }} />
  </Box>
);

// T74 Level 1: wraps a field whose editor is too wide/tall to share a
// ~530px column with its neighbor (multi-line text, SpeakToAs' two lists,
// card notes) so it spans both grid columns instead of narrowing.
//
// T88: `active` (default true) lets speakToAs toggle its span by editing
// state without unmounting its child. The child's *position* in the tree
// must never change based on that same state -- conditionally rendering
// <FullSpanField> only when active, versus the bare child otherwise, changes
// the element type at this position exactly when EditableArrayField's own
// internal `editing` state flips, so React discards and remounts a fresh
// instance instead of updating the existing one, silently resetting
// `editing` back to false right as it was set to true. Always rendering the
// same Box and only toggling its sx keeps the child mounted continuously.
const FullSpanField = ({ children, active = true }: { children: ReactNode; active?: boolean }) => (
  <Box sx={active ? { gridColumn: { lg: '1 / -1' } } : undefined}>{children}</Box>
);

export default function ContactInformation({
  contactId,
  card,
  crm,
  gender = '',
  editingField,
  editValue,
  validationError,
  onEditStart,
  onEditCancel,
  onEditSave,
  onEditValueChange,
  onUpdateCard,
  enabledFields,
  hiddenEmptyFields = [],
  onRevealField,
  onCustomizeFields,
  fieldDefinitions = [],
  fieldValuesByDefinition,
  onSaveFieldValue,
  fieldValuesLoaded = true,
  fieldValuesError,
  onRetryFieldValues,
  entityLinks,
}: ContactInformationProps) {
  const { t, i18n } = useTranslation();
  // #3204: phones with a '+' prefix are shown in international format once the
  // lazy libphonenumber chunk has loaded; tel:/sms: links and copy keep the
  // stored value.
  const formatPhone = usePhoneFormatter((card.phones ?? []).map((p) => p.number));
  // A value's type token: the flat home/work/cell vocabulary first, then the
  // neutral contexts (private, school, ...) a vCard import stores, and only
  // then the token as typed (#2681: "private" used to show raw).
  const typeLabel = (type: string) =>
    t(`contacts.types.${type}`, t(`contacts.contexts.${type}`, type));
  // Issue #2681: a context token ("private") reads in the user's language, like
  // the editors' own context pickers, instead of as a raw English word.
  const contextLabels = (contexts: string[]) =>
    contexts.map((c) => t(`contacts.contexts.${c}`, humanizeToken(c))).join(', ');
  const { formatBirthday, getBirthdayPlaceholder, calculateAge } = useDateFormat();
  const enabled = enabledFields ?? resolveEnabledFields(null);
  const isOn = (key: ContactFieldKey) => enabled.has(key);
  // Read-only fetch of the user's LinkFieldType registry (T34) — resolves
  // socialProfiles/otherOnlineServices/imppAddresses handles to tappable
  // links and, since T44, feeds the service-name Autocomplete in all three
  // fields' editors. Only fetched when one of those fields is actually
  // enabled: ListLinkFieldTypes does a write (lazy-seeds 19 defaults) on a
  // user's first call, and none of the three is in
  // DEFAULT_ENABLED_CONTACT_FIELDS, so an unconditional fetch would cost
  // every contact-page view for accounts that never touch this registry.
  const registryFieldsEnabled =
    isOn('socialProfiles') || isOn('otherOnlineServices') || isOn('imppAddresses');
  const { linkFieldTypes, refreshLinkFieldTypes } = useLinkFieldTypes();
  useEffect(() => {
    if (registryFieldsEnabled) void refreshLinkFieldTypes();
  }, [registryFieldsEnabled, refreshLinkFieldTypes]);

  // Split off projected addresses (`ent-` ids) so the editor only ever holds,
  // and saves, the contact's own.
  const ownAddresses = (card.addresses ?? []).filter((a) => !isProjectedElementId(a.id));
  const projectedAddresses = (card.addresses ?? []).filter((a) => isProjectedElementId(a.id));

  const birthday = getAnniversaryField(card.anniversaries, 'birth') || '';

  const birthdayAgeSuffix = useMemo(() => {
    if (!birthday) return undefined;
    const age = calculateAge(birthday);
    if (age === null) return undefined;
    return t('dashboard.yearsOld', { age });
  }, [birthday, t, calculateAge]);

  // Logical groupings for the General Info tab (field-ordering pass). A heading
  // is only shown when at least one of its fields is both enabled AND present
  // on this contact (T30) — a section with every field hidden or empty must not
  // leave an orphan heading behind.
  const showAbout = hasVisibleFields('about', { card, crm, enabled, gender });
  const showContact = hasVisibleFields('contact', { card, crm, enabled, gender });
  const showAddressThem = hasVisibleFields('genderAndPronouns', { card, crm, enabled, gender });
  const showNotes = hasVisibleFields('notes', { card, crm, enabled, gender });
  // Card metadata isn't a toggleable field — it renders the read-only imported
  // resource / related-entity sections, which themselves render nothing when
  // the card has none. Share that check so the heading doesn't appear over an
  // empty card (T30's original report: "Card Metadata showing when all fields
  // are hidden").
  const showMetadata = hasImportedResources(card) || hasRelatedToOrMembers(card);
  // Imported-resource lists (media, cryptoKeys, relatedTo, members, ...) can
  // grow arbitrarily large (a vCard can carry hundreds of entries), so the
  // whole section collapses behind its heading by default (v0.4.1). The data
  // is never lost — it just takes a click to reveal.
  const [metadataExpanded, setMetadataExpanded] = useState(false);

  // T88: speakToAs (pronouns) is full-span only while its own
  // EditableArrayField is being edited -- see the FullSpanField usage below.
  const [speakToAsEditing, setSpeakToAsEditing] = useState(false);

  // Gender is a top-level record field (not part of the Card/CRM envelope), so
  // it is passed in separately and shown here next to pronouns/grammatical
  // gender, where it conceptually belongs.
  const genderDisplay = GENDER_OPTIONS.includes(gender as (typeof GENDER_OPTIONS)[number])
    ? t(`contacts.${gender}`)
    : gender;

  // Every displayed field value gets a copy button (T34), tappable or not —
  // the ask is explicit that every field gets it, even ones with no other
  // action. Single-action fields (email, address, online-service handles,
  // raw links) become the tappable value itself, an <a href> around the
  // displayed text; phone is the only multi-action field (call vs text), so
  // it gets discrete icon buttons beside plain text instead of ambiguously
  // wrapping the whole value in one link.
  // A phone's TYPE tokens can carry more than one feature (vCard TYPE=VOICE,CELL
  // is a real, common iOS/Google export shape) -- `r.type` alone is only the
  // FIRST token (cardPhonesToValues' `features?.[0] || contexts?.[0]`), so a
  // cell number imported as "voice,cell" would otherwise show as a plain
  // landline with no text button, and a "voice,fax" number would wrongly
  // gain a call button. Check the full features/contexts arrays, falling
  // back to `type` only for rows that carry neither (e.g. minimal manually-
  // entered data where only a bare type string was ever set).
  const phoneHasToken = (r: ContactValue, token: string): boolean =>
    r.features?.includes(token) || r.contexts?.includes(token) || r.type === token || false;

  const renderPhoneList = (rows: ContactValue[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((r, i) => {
          const isFax = phoneHasToken(r, 'fax');
          const isCell = !isFax && phoneHasToken(r, 'cell');
          return (
            <Box
              // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
              key={i}
              sx={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 1,
              }}
            >
              <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.25 }}>
                  {r.pref === 1 && (
                    <StarIcon sx={{ fontSize: '0.85rem', color: 'primary.main', flexShrink: 0 }} />
                  )}
                  {!isFax ? (
                    <Typography
                      variant="body2"
                      component="a"
                      href={buildTelLink(r.value)}
                      data-user-content
                      sx={{ color: 'inherit' }}
                    >
                      {formatPhone(r.value)}
                      {r.type ? ` (${typeLabel(r.type)})` : ''}
                    </Typography>
                  ) : (
                    <Typography variant="body2" data-user-content>
                      {formatPhone(r.value)}
                      {r.type ? ` (${typeLabel(r.type)})` : ''}
                    </Typography>
                  )}
                </Box>
              </Box>
              <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
                {!isFax && (
                  <Tooltip title={t('contactDetail.call')}>
                    <IconButton
                      size="small"
                      color="primary"
                      component="a"
                      href={buildTelLink(r.value)}
                      aria-label={`${t('contactDetail.call')} ${r.value}`}
                    >
                      <PhoneIcon fontSize="inherit" />
                    </IconButton>
                  </Tooltip>
                )}
                {isCell && (
                  <Tooltip title={t('contactDetail.text')}>
                    <IconButton
                      size="small"
                      color="primary"
                      component="a"
                      href={buildSmsLink(r.value)}
                      aria-label={`${t('contactDetail.text')} ${r.value}`}
                    >
                      <SmsOutlinedIcon fontSize="inherit" />
                    </IconButton>
                  </Tooltip>
                )}
                <CopyButton value={r.value} label={`${t('contactDetail.phone')} ${r.value}`} />
              </Box>
            </Box>
          );
        })}
      </Stack>
    );
  };

  const renderEmailList = (rows: ContactValue[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((r, i) => (
          <Box
            // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
            key={i}
            sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}
          >
            <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
              <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.25 }}>
                {r.pref === 1 && (
                  <StarIcon sx={{ fontSize: '0.85rem', color: 'primary.main', flexShrink: 0 }} />
                )}
                <Typography
                  variant="body2"
                  component="a"
                  href={buildMailtoLink(r.value)}
                  data-user-content
                  sx={{ color: 'inherit' }}
                >
                  {r.value}
                  {r.type ? ` (${typeLabel(r.type)})` : ''}
                </Typography>
              </Box>
              {!looksLikeEmail(r.value) && (
                <Typography variant="caption" sx={{ color: 'warning.main' }}>
                  {t('contacts.emailLooksInvalid')}
                </Typography>
              )}
            </Box>
            <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
              <CopyButton value={r.value} label={`${t('contactDetail.email')} ${r.value}`} />
            </Box>
          </Box>
        ))}
      </Stack>
    );
  };

  // Shared by Card.Links (already full URLs by definition) and IMPP
  // addresses (uri-shaped, per T29): links directly if the value is both a
  // recognized absolute URI and passes the safe-scheme guard, else falls
  // back to plain text — always with a copy button.
  const renderUriValueList = (rows: ContactValue[] | undefined, copyLabel: string) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((r, i) => {
          const tappable = looksLikeAbsoluteUri(r.value) && isSafeUrlString(r.value);
          return (
            <Box
              // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
              key={i}
              sx={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 1,
              }}
            >
              <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
                <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.25 }}>
                  {r.pref === 1 && (
                    <StarIcon sx={{ fontSize: '0.85rem', color: 'primary.main', flexShrink: 0 }} />
                  )}
                  {tappable ? (
                    <Typography
                      variant="body2"
                      component="a"
                      href={r.value}
                      target="_blank"
                      rel="noopener noreferrer"
                      data-user-content
                      sx={{ color: 'inherit', wordBreak: 'break-all' }}
                    >
                      {r.value}
                      {r.type ? ` (${typeLabel(r.type)})` : ''}
                    </Typography>
                  ) : (
                    <Typography variant="body2" data-user-content sx={{ wordBreak: 'break-all' }}>
                      {r.value}
                      {r.type ? ` (${typeLabel(r.type)})` : ''}
                    </Typography>
                  )}
                </Box>
              </Box>
              <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
                {r.value && <CopyButton value={r.value} label={`${copyLabel} ${r.value}`} />}
              </Box>
            </Box>
          );
        })}
      </Stack>
    );
  };

  const renderAddressList = (rows: ContactAddress[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((a, i) => {
          const formatted = formatAddressDisplay(a, i18n.language);
          const href = buildAddressLink(a);
          const suffix = a.type ? ` (${t(`contacts.types.${a.type}`, a.type)})` : '';
          return (
            <Box
              // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
              key={i}
              sx={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 1,
              }}
            >
              <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
                {href ? (
                  <Typography
                    variant="body2"
                    component="a"
                    href={href}
                    target="_blank"
                    rel="noopener noreferrer"
                    data-user-content
                    sx={{ color: 'inherit' }}
                  >
                    {formatted}
                    {suffix}
                  </Typography>
                ) : (
                  <Typography variant="body2" data-user-content>
                    {formatted}
                    {suffix}
                  </Typography>
                )}
              </Box>
              <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
                {a.sensitivity && a.sensitivity !== 'normal' && (
                  <Tooltip title={t('contacts.addressFields.sensitivityIndicator')}>
                    <LockOutlinedIcon
                      fontSize="small"
                      color="action"
                      titleAccess={t('contacts.addressFields.sensitivityIndicator')}
                    />
                  </Tooltip>
                )}
                {formatted && (
                  <CopyButton
                    value={formatted}
                    label={`${t('contactDetail.address')} ${formatted}`}
                  />
                )}
              </Box>
            </Box>
          );
        })}
      </Stack>
    );
  };

  // Shared by SocialProfiles, OtherOnlineServices and IMPP (T44 routes IMPP
  // through this same registry-aware renderer instead of renderUriValueList,
  // so an IMPP handle resolves through the user's LinkFieldType registry the
  // way the other two fields do). `copyLabel` is the field name used in the
  // copy button's aria-label.
  const renderOnlineServices = (rows: CardOnlineService[] | undefined, copyLabel: string) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((s, i) => {
          const label = `${s.service ? `${s.service}: ` : ''}${s.uri || s.user || ''}`;
          const href = resolveOnlineServiceLink(s, linkFieldTypes);
          const suffix = s.contexts?.length ? ` (${contextLabels(s.contexts)})` : '';
          const copyValue = s.uri || s.user || label;
          const matched = matchLinkFieldType(s.service, linkFieldTypes);
          const iconPath = resolveLinkFieldTypeIcon(matched?.icon);
          return (
            <Box
              // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
              key={i}
              sx={{
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 1,
              }}
            >
              <Box
                sx={{
                  minWidth: 0,
                  overflowWrap: 'anywhere',
                  display: 'flex',
                  alignItems: 'center',
                  gap: 0.5,
                }}
              >
                <SvgIcon fontSize="small" sx={{ flexShrink: 0 }}>
                  <path d={iconPath} />
                </SvgIcon>
                {href ? (
                  <Typography
                    variant="body2"
                    component="a"
                    href={href}
                    target="_blank"
                    rel="noopener noreferrer"
                    sx={{ color: 'inherit', wordBreak: 'break-all' }}
                  >
                    {label}
                    {suffix}
                  </Typography>
                ) : (
                  <Typography variant="body2" sx={{ wordBreak: 'break-all' }}>
                    {label}
                    {suffix}
                  </Typography>
                )}
              </Box>
              <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
                {copyValue && <CopyButton value={copyValue} label={`${copyLabel} ${copyValue}`} />}
              </Box>
            </Box>
          );
        })}
      </Stack>
    );
  };

  const renderKeywords = (rows: string[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack direction="row" spacing={0.5} sx={{ flexWrap: 'wrap', alignItems: 'center', gap: 1 }}>
        {rows.map((k, i) => (
          // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
          <Box key={i} sx={{ display: 'flex', alignItems: 'center', gap: 0.25 }}>
            <Typography variant="body2">#{k}</Typography>
            <CopyButton value={k} label={t('contacts.keywordsLabel')} />
          </Box>
        ))}
      </Stack>
    );
  };

  const renderCardNotes = (rows: CardNote[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((n, i) => (
          <Box
            // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
            key={i}
            sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}
          >
            <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
              <Typography variant="body2" sx={{ whiteSpace: 'pre-wrap' }}>
                {n.note}
              </Typography>
            </Box>
            <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
              {n.note && <CopyButton value={n.note} label={t('contacts.cardNotesLabel')} />}
            </Box>
          </Box>
        ))}
      </Stack>
    );
  };

  const renderPreferredLanguages = (rows: CardLanguagePref[] | undefined) => {
    if (!rows || rows.length === 0)
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    return (
      <Stack spacing={0.25}>
        {rows.map((l, i) => (
          <Box
            // biome-ignore lint/suspicious/noArrayIndexKey: flat rows, no stable id; not reordered
            key={i}
            sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}
          >
            <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
              <Typography variant="body2">
                {l.language}
                {l.contexts?.length ? ` (${contextLabels(l.contexts)})` : ''}
              </Typography>
            </Box>
            <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
              {l.language && (
                <CopyButton value={l.language} label={t('contacts.preferredLanguagesLabel')} />
              )}
            </Box>
          </Box>
        ))}
      </Stack>
    );
  };

  const renderSpeakToAs = (s: CardSpeakToAs | undefined) => {
    if (!s || (!s.pronouns?.length && !s.grammaticalGenders?.length)) {
      return (
        <Typography
          variant="body2"
          sx={{
            color: 'text.disabled',
          }}
        >
          —
        </Typography>
      );
    }
    const parts: string[] = [];
    if (s.pronouns?.length) parts.push(s.pronouns.map((p) => p.pronouns).join(', '));
    if (s.grammaticalGenders?.length) {
      parts.push(
        s.grammaticalGenders
          .map((g) => t(`contacts.speakToAs.gramGender.${g.value}`, g.value))
          .join(', '),
      );
    }
    const combined = parts.join(' · ');
    return (
      <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1 }}>
        <Box sx={{ minWidth: 0, overflowWrap: 'anywhere' }}>
          <Typography variant="body2">{combined}</Typography>
        </Box>
        <Box sx={{ flexShrink: 0, display: 'flex', alignItems: 'center', gap: 0.25 }}>
          {combined && <CopyButton value={combined} label={t('contacts.speakToAsLabel')} />}
        </Box>
      </Box>
    );
  };

  return (
    <Card sx={{ minWidth: 0 }}>
      <CardContent sx={{ py: 2 }}>
        {onCustomizeFields && (
          <ContactFieldToolbar
            hiddenEmptyFields={hiddenEmptyFields}
            onReveal={(key) => onRevealField?.(key)}
            onCustomize={onCustomizeFields}
          />
        )}
        {/* T74 Level 1: two-column field-row grid at lg+ so a field's action
            cluster lands ~530px from its value instead of ~1136px. A plain
            Box with gridAutoFlow: 'row' (the default) preserves the current
            top-to-bottom, left-to-right field order -- gap replaces Stack's
            margin-based spacing, so this can't double up with it. Below lg
            it's a single column, byte-identical to today. */}
        <Box
          sx={{
            display: 'grid',
            // T88: minmax(0, ...) floors each track so a long unbreakable
            // value (a bare 1fr is minmax(auto, 1fr)) can't force a column
            // past 50% -- EditableField/EditableArrayField's own minWidth: 0
            // mitigated this per-field, but the grid itself had no floor.
            gridTemplateColumns: { xs: '1fr', lg: 'repeat(2, minmax(0, 1fr))' },
            columnGap: 3,
            rowGap: 2,
            alignItems: 'start',
          }}
        >
          {showAbout && <SectionHeading label={t('contactDetail.section.about')} />}

          {isOn('birthday') && (
            <EditableField
              icon={<CakeIcon sx={iconSx} />}
              label={t('contactDetail.birthday')}
              field="birthday"
              value={birthday}
              formattedDisplayValue={
                birthday ? (
                  <FormattedDate value={birthday}>{formatBirthday(birthday)}</FormattedDate>
                ) : undefined
              }
              placeholder={getBirthdayPlaceholder()}
              helperText={t('contacts.birthdayFormat')}
              displaySuffix={birthdayAgeSuffix}
              isEditing={editingField === 'birthday'}
              editValue={editValue}
              validationError={validationError}
              onEditStart={onEditStart}
              onEditCancel={onEditCancel}
              onEditSave={onEditSave}
              onEditValueChange={onEditValueChange}
            />
          )}

          {isOn('preferredLanguages') && (
            <EditableArrayField<CardLanguagePref[]>
              icon={<LanguageIcon sx={iconSx} />}
              label={t('contacts.preferredLanguagesLabel')}
              value={card.preferredLanguages || []}
              cloneValue={(v) => v.map((x) => ({ ...x }))}
              renderDisplay={renderPreferredLanguages}
              renderEditor={(draft, setDraft) => (
                <PreferredLanguagesEditor
                  label={t('contacts.preferredLanguagesLabel')}
                  value={draft}
                  onChange={setDraft}
                />
              )}
              onSave={(draft) =>
                onUpdateCard({ preferredLanguages: draft.length ? draft : undefined })
              }
            />
          )}

          {isOn('keywords') && (
            <EditableArrayField<string[]>
              icon={<BadgeIcon sx={iconSx} />}
              label={t('contacts.keywordsLabel')}
              value={card.keywords || []}
              cloneValue={(v) => [...v]}
              renderDisplay={renderKeywords}
              renderEditor={(draft, setDraft) => (
                <KeywordsEditor
                  label={t('contacts.keywordsLabel')}
                  value={draft}
                  onChange={setDraft}
                />
              )}
              onSave={(draft) => onUpdateCard({ keywords: draft.length ? draft : undefined })}
            />
          )}

          {showContact && <SectionHeading label={t('contactDetail.section.contact')} />}

          {isOn('phones') && (
            <EditableArrayField<ContactValue[]>
              icon={<PhoneIcon sx={iconSx} />}
              label={t('contactDetail.phone')}
              value={cardPhonesToValues(card.phones)}
              cloneValue={cloneValues}
              renderDisplay={renderPhoneList}
              renderEditor={(draft, setDraft) => (
                <MultiValueField
                  label={t('contacts.phone')}
                  value={draft}
                  onChange={setDraft}
                  valueType="tel"
                  defaultType="cell"
                />
              )}
              onSave={(draft) => onUpdateCard({ phones: valuesToCardPhones(draft) })}
            />
          )}

          {isOn('addresses') && (
            <Box>
              <EditableArrayField<ContactAddress[]>
                icon={<HomeIcon sx={iconSx} />}
                label={t('contactDetail.address')}
                value={cardAddressesToValues(ownAddresses, crm.periods)}
                cloneValue={cloneValues}
                renderDisplay={renderAddressList}
                renderEditor={(draft, setDraft) => (
                  <AddressFields
                    label={t('contacts.address')}
                    value={draft}
                    onChange={setDraft}
                    contactId={contactId}
                  />
                )}
                onSave={(draft) => {
                  const { addresses, periods } = addressesToCardAndPeriods(draft);
                  return onUpdateCard({ addresses }, { periods });
                }}
              />
              {projectedAddresses.length > 0 && (
                <Stack spacing={0.5} sx={{ pl: 4, mt: 0.5 }}>
                  {cardAddressesToValues(projectedAddresses).map((a, i) => (
                    <Box
                      key={projectedAddresses[i].id}
                      sx={{ display: 'flex', alignItems: 'center', gap: 1, flexWrap: 'wrap' }}
                    >
                      <Typography variant="body2" sx={{ overflowWrap: 'anywhere' }}>
                        {formatAddressDisplay(a, i18n.language)}
                      </Typography>
                      <ProjectedFromChip
                        elementId={projectedAddresses[i].id}
                        entityLinks={entityLinks}
                      />
                    </Box>
                  ))}
                </Stack>
              )}
            </Box>
          )}

          {isOn('emails') && (
            <EditableArrayField<ContactValue[]>
              icon={<EmailIcon sx={iconSx} />}
              label={t('contactDetail.email')}
              value={cardEmailsToValues(card.emails)}
              cloneValue={cloneValues}
              renderDisplay={renderEmailList}
              renderEditor={(draft, setDraft) => (
                <MultiValueField
                  label={t('contacts.email')}
                  value={draft}
                  onChange={setDraft}
                  valueType="email"
                  defaultType="home"
                />
              )}
              onSave={(draft) => onUpdateCard({ emails: valuesToCardEmails(draft) })}
            />
          )}

          {isOn('socialProfiles') && (
            <EditableArrayField<CardOnlineService[]>
              icon={<LanguageIcon sx={iconSx} />}
              label={t('contacts.socialProfiles')}
              value={card.socialProfiles || []}
              cloneValue={(v) => v.map((x) => ({ ...x }))}
              renderDisplay={(rows) => renderOnlineServices(rows, t('contacts.socialProfiles'))}
              renderEditor={(draft, setDraft) => (
                <OnlineServiceEditor
                  label={t('contacts.socialProfiles')}
                  value={draft}
                  onChange={setDraft}
                  showService
                  linkFieldTypes={linkFieldTypes.filter((lt) => lt.category === 'social')}
                />
              )}
              onSave={(draft) => onUpdateCard({ socialProfiles: draft.length ? draft : undefined })}
            />
          )}

          {isOn('otherOnlineServices') && (
            <EditableArrayField<CardOnlineService[]>
              icon={<LanguageIcon sx={iconSx} />}
              label={t('contacts.otherOnlineServices')}
              value={card.otherOnlineServices || []}
              cloneValue={(v) => v.map((x) => ({ ...x }))}
              renderDisplay={(rows) =>
                renderOnlineServices(rows, t('contacts.otherOnlineServices'))
              }
              renderEditor={(draft, setDraft) => (
                <OnlineServiceEditor
                  label={t('contacts.otherOnlineServices')}
                  value={draft}
                  onChange={setDraft}
                  showService
                  linkFieldTypes={linkFieldTypes.filter((lt) => lt.category === 'other')}
                />
              )}
              onSave={(draft) =>
                onUpdateCard({ otherOnlineServices: draft.length ? draft : undefined })
              }
            />
          )}

          {isOn('imppAddresses') && (
            <EditableArrayField<CardOnlineService[]>
              icon={<ChatIcon sx={iconSx} />}
              label={t('contacts.impps')}
              value={card.imppAddresses || []}
              cloneValue={cloneValues}
              renderDisplay={(rows) => renderOnlineServices(rows, t('contacts.impps'))}
              renderEditor={(draft, setDraft) => (
                <OnlineServiceEditor
                  label={t('contacts.impps')}
                  value={draft}
                  onChange={setDraft}
                  linkFieldTypes={linkFieldTypes.filter((lt) => lt.category === 'messaging')}
                />
              )}
              onSave={(draft) => onUpdateCard({ imppAddresses: draft.length ? draft : undefined })}
            />
          )}

          {isOn('links') && (
            <EditableArrayField<ContactValue[]>
              icon={<LanguageIcon sx={iconSx} />}
              label={t('contacts.urls')}
              value={cardLinksToValues(card.links)}
              cloneValue={cloneValues}
              renderDisplay={(rows) => renderUriValueList(rows, t('contacts.urls'))}
              renderEditor={(draft, setDraft) => (
                <MultiValueField
                  label={t('contacts.urls')}
                  value={draft}
                  onChange={setDraft}
                  valueType="url"
                  defaultType="home"
                />
              )}
              onSave={(draft) => onUpdateCard({ links: valuesToCardLinks(draft) })}
            />
          )}

          {showAddressThem && (
            <SectionHeading label={t('contactDetail.section.genderAndPronouns')} />
          )}

          {isOn('gender') && (
            <EditableField
              icon={<PersonOutlineIcon sx={iconSx} />}
              label={t('contacts.gender')}
              field="gender"
              value={gender}
              formattedDisplayValue={genderDisplay}
              isEditing={editingField === 'gender'}
              editValue={editValue}
              validationError={validationError}
              onEditStart={onEditStart}
              onEditCancel={onEditCancel}
              onEditSave={onEditSave}
              onEditValueChange={onEditValueChange}
              options={[...GENDER_OPTIONS]}
              getOptionLabel={(v) =>
                GENDER_OPTIONS.includes(v as (typeof GENDER_OPTIONS)[number])
                  ? t(`contacts.${v}`)
                  : v
              }
              placeholder={t('contacts.selectGender')}
            />
          )}

          {isOn('speakToAs') && (
            // T88: renderSpeakToAs' display is one short line -- no reason to
            // hold a full row's width (and doing so left a hole beside
            // Gender, since a full-span item can't sit mid-row). Its editor
            // has several sub-fields and does need the width, so only span
            // while actually editing -- see FullSpanField's own comment for
            // why EditableArrayField must stay mounted at this same position
            // regardless of `active`, not be swapped for a bare child.
            <FullSpanField active={speakToAsEditing}>
              <EditableArrayField<CardSpeakToAs>
                icon={<BadgeIcon sx={iconSx} />}
                label={t('contacts.speakToAsLabel')}
                value={card.speakToAs || { grammaticalGenders: [], pronouns: [] }}
                cloneValue={(v) => ({
                  grammaticalGenders: (v.grammaticalGenders || []).map((g) => ({ ...g })),
                  pronouns: (v.pronouns || []).map((p) => ({ ...p })),
                })}
                renderDisplay={renderSpeakToAs}
                renderEditor={(draft, setDraft) => (
                  <SpeakToAsEditor value={draft} onChange={setDraft} />
                )}
                onSave={(draft) =>
                  onUpdateCard({
                    speakToAs:
                      draft.pronouns?.length || draft.grammaticalGenders?.length
                        ? draft
                        : undefined,
                  })
                }
                onEditingChange={setSpeakToAsEditing}
              />
            </FullSpanField>
          )}

          {showNotes && <SectionHeading label={t('contactDetail.section.notes')} />}

          {isOn('cardNotes') && (
            <FullSpanField>
              <EditableArrayField<CardNote[]>
                icon={
                  <SvgIcon sx={iconSx}>
                    <path d={mdiNoteMultipleOutline} />
                  </SvgIcon>
                }
                label={t('contacts.cardNotesLabel')}
                value={card.notes || []}
                cloneValue={(v) =>
                  v.map((x) => ({ ...x, author: x.author ? { ...x.author } : undefined }))
                }
                renderDisplay={renderCardNotes}
                renderEditor={(draft, setDraft) => (
                  <CardNotesEditor
                    label={t('contacts.cardNotesLabel')}
                    value={draft}
                    onChange={setDraft}
                  />
                )}
                onSave={(draft) => onUpdateCard({ notes: draft.length ? draft : undefined })}
              />
            </FullSpanField>
          )}

          {/* T88: no longer FullSpanField -- both are multiline EditableFields
              (which already wrap fine in a ~530px column), and pairing them
              side by side is what the report asked for. Together with
              cardNotes staying full-span above them, this closes the
              two-consecutive-full-span run that forced the whole Notes
              section single-column. */}
          {isOn('how_we_met') && (
            <EditableField
              icon={<PeopleIcon sx={{ ...iconSx, mt: 0.5 }} />}
              label={t('contactDetail.howWeMet')}
              field="how_we_met"
              value={crm.how_we_met || ''}
              multiline
              isEditing={editingField === 'how_we_met'}
              editValue={editValue}
              validationError={validationError}
              onEditStart={onEditStart}
              onEditCancel={onEditCancel}
              onEditSave={onEditSave}
              onEditValueChange={onEditValueChange}
            />
          )}

          {isOn('contact_information') && (
            <EditableField
              icon={
                <SvgIcon sx={{ ...iconSx, mt: 0.5 }}>
                  <path d={mdiNoteMultipleOutline} />
                </SvgIcon>
              }
              label={t('contactDetail.additionalInfo')}
              field="contact_information"
              value={crm.contact_information || ''}
              multiline
              isEditing={editingField === 'contact_information'}
              editValue={editValue}
              validationError={validationError}
              onEditStart={onEditStart}
              onEditCancel={onEditCancel}
              onEditSave={onEditSave}
              onEditValueChange={onEditValueChange}
            />
          )}

          {/* Custom Fields (v2, T6/T7): one row per FieldDefinition, rendered
              per type by CustomFieldValueRow. */}
          {fieldValuesError && fieldDefinitions.length > 0 && (
            <LoadError
              message={fieldValuesError}
              onRetry={onRetryFieldValues}
              sx={{ gridColumn: { lg: '1 / -1' } }}
            />
          )}
          <CustomFieldGroups
            readOnly={!fieldValuesLoaded}
            definitions={fieldDefinitions}
            valuesByDefinition={fieldValuesByDefinition}
            onSave={onSaveFieldValue || (() => Promise.resolve())}
          />

          {/* Card metadata: the read-only imported-resource + relatedTo/members
              sections  — present to prevent silent data loss and to
              make imported data visible, not editable (full editing UI is
              T29b). Grouped under the same "Card metadata" heading the header
              and Add-dialog use for language/contact-kind. Collapsible because
              these lists can grow arbitrarily large (v0.4.1). */}
          {showMetadata && (
            <Box sx={{ gridColumn: { lg: '1 / -1' } }}>
              <Button
                fullWidth
                onClick={() => setMetadataExpanded((v) => !v)}
                aria-expanded={metadataExpanded}
                aria-label={
                  metadataExpanded
                    ? t('contactDetail.section.metadataCollapse')
                    : t('contactDetail.section.metadataExpand')
                }
                endIcon={
                  <ExpandMoreIcon
                    sx={{
                      transform: metadataExpanded ? 'rotate(180deg)' : 'none',
                      transition: 'transform 0.2s',
                    }}
                  />
                }
                sx={{
                  justifyContent: 'space-between',
                  px: 0,
                  py: 0.5,
                  color: 'text.secondary',
                  textTransform: 'none',
                  fontWeight: 'inherit',
                  '&:hover': { bgcolor: 'transparent', color: 'text.primary' },
                }}
              >
                <Typography variant="overline" sx={{ letterSpacing: 0.08, fontSize: '0.72rem' }}>
                  {t('contactDetail.section.metadata')}
                </Typography>
              </Button>
              <Divider sx={{ mt: 0.5 }} />
              <Collapse in={metadataExpanded}>
                <ImportedResourcesSection card={card} />
                <RelatedToMembersSection card={card} />
              </Collapse>
            </Box>
          )}
        </Box>
      </CardContent>
    </Card>
  );
}
