import { createTheme, ThemeProvider } from '@mui/material/styles';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import type { Card, CRMEnvelope } from '../api/contacts';
import type { ContactEntityLink } from '../api/entities';
import { getLinkFieldTypes } from '../api/linkFieldTypes';
import { geocodeDraft } from '../api/map';
import type { ContactFieldKey } from '../contactFields';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import i18n from '../i18n/config';
import { LINK_FIELD_TYPE_ICON_FALLBACK, resolveLinkFieldTypeIcon } from '../linkFieldTypeIcons';
import { LINK_FIELD_TYPE_ICON_PATHS } from '../linkFieldTypeIcons.generated';
import ContactInformation from './ContactInformation';

// This codebase's vitest setup does not auto-cleanup between tests (no
// `globals: true`, setupTests.ts doesn't register it) -- without this,
// each test's render accumulates in the DOM and later tests see duplicate
// elements from earlier ones.
afterEach(cleanup);

const defaultTheme = createTheme();

function mockMatchMedia(matches: boolean) {
  window.matchMedia = vi.fn().mockImplementation(() => ({
    matches,
    media: '',
    onchange: null,
    addListener: vi.fn(),
    removeListener: vi.fn(),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    dispatchEvent: vi.fn(),
  }));
}

// ContactInformation fetches the user's LinkFieldType registry on mount
// (T34, gated on socialProfiles/otherOnlineServices being enabled) to
// resolve social/other-online-service handles to links. Mocking the API
// module directly (rather than stubbing global fetch to fail) lets tests
// control what the registry actually contains, so the resolution path
// itself gets exercised, not just its "nothing matched" fallback.
vi.mock('../api/linkFieldTypes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/linkFieldTypes')>();
  return { ...actual, getLinkFieldTypes: vi.fn() };
});

vi.mock('../api/map', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/map')>()),
  geocodeDraft: vi.fn(),
}));

beforeEach(() => {
  vi.mocked(geocodeDraft).mockReset();
  vi.mocked(getLinkFieldTypes).mockReset().mockResolvedValue([]);
});

function renderInformation(
  card: Card = {},
  crm: CRMEnvelope = {},
  opts: {
    onUpdateCard?: (patch: Partial<Card>, crmPatch?: Partial<CRMEnvelope>) => Promise<void>;
    enabledFields?: Set<ContactFieldKey>;
    contactId?: number;
    entityLinks?: ContactEntityLink[];
    editingField?: string | null;
    editValue?: string;
  } = {},
) {
  const onUpdateCard = opts.onUpdateCard ?? vi.fn(async () => {});
  const result = render(
    <ThemeProvider theme={defaultTheme}>
      <SnackbarProvider>
        <DateFormatProvider>
          <MemoryRouter>
            <ContactInformation
              card={card}
              crm={crm}
              editingField={opts.editingField ?? null}
              editValue={opts.editValue ?? ''}
              validationError=""
              onEditStart={vi.fn()}
              onEditCancel={vi.fn()}
              onEditSave={vi.fn()}
              onEditValueChange={vi.fn()}
              onUpdateCard={onUpdateCard}
              enabledFields={opts.enabledFields}
              contactId={opts.contactId}
              entityLinks={opts.entityLinks}
            />
          </MemoryRouter>
        </DateFormatProvider>
      </SnackbarProvider>
    </ThemeProvider>,
  );
  return { ...result, onUpdateCard };
}

// Scopes to the EditableArrayField row whose caption text matches `label`
// (e.g. "Phone") -- every row shares the generic "Edit"/copy aria-labels,
// so tests must not query those globally.
// T109: the caption now shares a flex wrapper with its edit pencil, so the
// outer row is three levels up from the caption (wrapper -> value box ->
// row) instead of two.
function fieldRow(label: string): HTMLElement {
  const caption = screen.getByText(label);
  const outerBox = caption.parentElement?.parentElement?.parentElement;
  if (!outerBox) throw new Error(`could not locate field row for "${label}"`);
  return outerBox as HTMLElement;
}

test('renders the General Information content without any tab navigation (T31)', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  expect(screen.getByText('Phone')).toBeInTheDocument();
  expect(screen.queryByRole('tablist')).toBeNull();
  expect(screen.queryByLabelText('contact information sections')).toBeNull();
});

test('shows no tab or dropdown navigation on mobile viewports either (T31)', () => {
  mockMatchMedia(true);
  renderInformation();
  expect(screen.queryByRole('tablist')).toBeNull();
  expect(screen.queryByLabelText('contact information sections')).toBeNull();
});

// --- T30: hide section subtitles when the section has nothing to show ---

// Issue #1725: the birthday editor must show the accepted date shapes, with a
// year-less example alongside the full one.
test('birthday editor shows literal date-format examples', () => {
  renderInformation({}, {}, { editingField: 'birthday' });

  expect(within(fieldRow('Birthday')).getByText(/1990-06-15/)).toBeInTheDocument();
  expect(within(fieldRow('Birthday')).getByText(/--12-25/)).toBeInTheDocument();
});

test('hides the About subtitle when every About field is disabled', () => {
  renderInformation({}, {}, { enabledFields: new Set<ContactFieldKey>(['emails']) });
  expect(screen.queryByText('About')).toBeNull();
});

test('hides the Contact subtitle when its fields are present but disabled', () => {
  // A value on the contact is not enough — the field must also be enabled in
  // field-visibility settings (the ticket's "non-empty but hidden" trap).
  renderInformation(
    { phones: [{ number: '+15551234567' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['birthday']) },
  );
  expect(screen.queryByText('Contact')).toBeNull();
});

// Issue #1789: a contact page must use one empty-value placeholder, not "-" for
// Gender and "—" for Address.
test('uses the same em-dash placeholder for empty Gender and Address', () => {
  renderInformation();
  expect(within(fieldRow('Gender')).getByText('—')).toBeInTheDocument();
  expect(within(fieldRow('Address')).getByText('—')).toBeInTheDocument();
  expect(within(fieldRow('Gender')).queryByText('-')).toBeNull();
  expect(within(fieldRow('Address')).queryByText('-')).toBeNull();
});

test('hides the About subtitle when its fields are enabled but empty', () => {
  // The reverse trap: enabled in settings but nothing on the contact.
  renderInformation(
    {},
    {},
    {
      enabledFields: new Set<ContactFieldKey>([
        'birthday',
        'anniversary',
        'anniversaries',
        'keywords',
        'preferredLanguages',
      ]),
    },
  );
  expect(screen.queryByText('About')).toBeNull();
});

test('shows the Contact subtitle when a field is enabled and present', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  expect(screen.getByText('Contact')).toBeInTheDocument();
});

test('hides the Card metadata heading when the card has no imported resources or related entities', () => {
  renderInformation({}, {}, { enabledFields: new Set<ContactFieldKey>(['emails']) });
  expect(screen.queryByText('Card metadata')).toBeNull();
});

test('shows the Card metadata heading when the card has imported resources', () => {
  renderInformation({ media: [{ uri: 'https://example.com/photo.jpg' }] });
  expect(screen.getByText('Card metadata')).toBeInTheDocument();
});

test('shows the Card metadata heading when the card has related entities', () => {
  renderInformation({ relatedTo: [{ target: 'urn:uuid:1234' }] });
  expect(screen.getByText('Card metadata')).toBeInTheDocument();
});

// v0.4.1: the Card metadata section can grow arbitrarily large (imported
// resource lists, relatedTo/members), so it collapses behind its heading by
// default and expands on click.
test('Card metadata content is collapsed by default (v0.4.1)', () => {
  renderInformation({ media: [{ uri: 'https://example.com/photo.jpg' }] });
  expect(screen.getByText('Card metadata')).toBeInTheDocument();
  // The expand affordance is present, the heavy content is not visible.
  expect(screen.getByLabelText('Expand card metadata')).toBeInTheDocument();
  expect(screen.queryByText('Imported Resources')).not.toBeVisible();
  expect(screen.queryByText('https://example.com/photo.jpg')).not.toBeVisible();
});

test('clicking the Card metadata heading expands the section (v0.4.1)', () => {
  renderInformation({ media: [{ uri: 'https://example.com/photo.jpg' }] });

  const toggle = screen.getByLabelText('Expand card metadata');
  fireEvent.click(toggle);

  expect(screen.getByText('Imported Resources')).toBeInTheDocument();
  expect(screen.getByText('https://example.com/photo.jpg')).toBeInTheDocument();
  expect(screen.getByLabelText('Collapse card metadata')).toBeInTheDocument();
});

test('long unbroken email addresses wrap instead of overflowing (T28)', () => {
  const email = 'averyveryveryverylongunbrokenword@example.com';
  renderInformation({ emails: [{ address: email, contexts: ['home'] }] });
  // The row renders `value (type)`, so match the address as a substring.
  expect(screen.getByText(new RegExp(email))).toBeInTheDocument();
  // The email row's wrapping container carries the overflow-wrap:anywhere
  // rule so a single unbroken word cannot force horizontal scroll.
  const styles = Array.from(document.head.querySelectorAll('style'))
    .map((s) => s.textContent)
    .join('\n');
  expect(styles).toContain('overflow-wrap:anywhere');
});

// --- T34: tappable fields + copy buttons ---

test('a cell phone gets call, text, and copy actions', () => {
  renderInformation({ phones: [{ number: '+15551234567', features: ['cell'] }] });
  const row = fieldRow('Phone');
  expect(within(row).getByLabelText(/^Call /)).toHaveAttribute('href', 'tel:+15551234567');
  expect(within(row).getByLabelText(/^Text /)).toHaveAttribute('href', 'sms:+15551234567');
  expect(within(row).getByLabelText(/^Copy Phone /)).toBeInTheDocument();
});

test('a landline (home/work/other) phone gets call and copy, but no text action', () => {
  renderInformation({ phones: [{ number: '+15559876543', contexts: ['home'] }] });
  const row = fieldRow('Phone');
  expect(within(row).getByLabelText(/^Call /)).toHaveAttribute('href', 'tel:+15559876543');
  expect(within(row).queryByLabelText(/^Text /)).toBeNull();
  expect(within(row).getByLabelText(/^Copy Phone /)).toBeInTheDocument();
});

test('a fax number gets copy only -- no call or text action', () => {
  renderInformation({ phones: [{ number: '+15550001111', features: ['fax'] }] });
  const row = fieldRow('Phone');
  expect(within(row).queryByLabelText(/^Call /)).toBeNull();
  expect(within(row).queryByLabelText(/^Text /)).toBeNull();
  expect(within(row).getByLabelText(/^Copy Phone /)).toBeInTheDocument();
});

// A combo device carrying both the "fax" and "cell" features -- the fax
// flag must win over both actions (no vendor actually texts a fax line).
test('a phone flagged both fax and cell suppresses call and text, per the fax override', () => {
  renderInformation({ phones: [{ number: '+15550009999', features: ['fax', 'cell'] }] });
  const row = fieldRow('Phone');
  expect(within(row).queryByLabelText(/^Call /)).toBeNull();
  expect(within(row).queryByLabelText(/^Text /)).toBeNull();
});

// Real-world CardDAV/vCard imports commonly carry TYPE=VOICE,CELL or
// TYPE=VOICE,FAX (multiple tokens) rather than a single bare "cell"/"fax" --
// cardPhonesToValues' derived `type` is only the FIRST token, so the button
// logic must check the full features/contexts arrays, not just `r.type`.
test('a multi-token cell number (features: [voice, cell]) still gets a text action', () => {
  renderInformation({ phones: [{ number: '+15551112222', features: ['voice', 'cell'] }] });
  const row = fieldRow('Phone');
  expect(within(row).getByLabelText(/^Text /)).toHaveAttribute('href', 'sms:+15551112222');
});

test('a multi-token fax number (features: [voice, fax]) does not get a call action', () => {
  renderInformation({ phones: [{ number: '+15553334444', features: ['voice', 'fax'] }] });
  const row = fieldRow('Phone');
  expect(within(row).queryByLabelText(/^Call /)).toBeNull();
});

test('a stored email that does not look like an address is called out, but still shown', () => {
  renderInformation({
    emails: [
      { address: 'imported-junk', contexts: ['home'] },
      { address: 'alice@example.com', contexts: ['work'] },
    ],
  });
  const row = fieldRow('Email');

  expect(within(row).getByText(/imported-junk/)).toBeInTheDocument();
  expect(within(row).getAllByText(/doesn't look like an email address/i)).toHaveLength(1);
});

test('an email is itself a mailto: link, plus a copy action', () => {
  renderInformation({ emails: [{ address: 'alice@example.com', contexts: ['home'] }] });
  const row = fieldRow('Email');
  const link = within(row).getByText(/alice@example\.com/);
  expect(link.closest('a')).toHaveAttribute('href', 'mailto:alice@example.com');
  // #2536: the address itself is data, not translated copy.
  expect(link).toHaveAttribute('data-user-content');
  expect(within(row).getByLabelText(/^Copy Email /)).toBeInTheDocument();
});

test('an address with no coordinates links to a map search built from the formatted address', () => {
  renderInformation({
    addresses: [
      {
        components: [
          { kind: 'locality', value: 'Springfield' },
          { kind: 'region', value: 'IL' },
        ],
      },
    ],
  });
  const row = fieldRow('Address');
  const link = within(row).getByText(/Springfield, IL/);
  expect(link.closest('a')).toHaveAttribute(
    'href',
    `https://maps.google.com/?q=${encodeURIComponent('Springfield, IL')}`,
  );
  expect(within(row).getByLabelText(/^Copy Address /)).toBeInTheDocument();
});

test('an address with coordinates links to the geo: URI directly', () => {
  renderInformation({
    addresses: [
      { components: [{ kind: 'locality', value: 'Springfield' }], coordinates: 'geo:39.78,-89.65' },
    ],
  });
  const row = fieldRow('Address');
  const link = within(row).getByText(/Springfield/);
  expect(link.closest('a')).toHaveAttribute('href', 'geo:39.78,-89.65');
});

test.each(['private', 'secret'] as const)(
  'a %s address shows an accessible lock indicator on the detail view',
  (sensitivity) => {
    renderInformation({
      addresses: [{ components: [{ kind: 'locality', value: 'Springfield' }], sensitivity }],
    });
    expect(
      within(fieldRow('Address')).getByRole('img', { name: /withheld from sync, exports/ }),
    ).toBeInTheDocument();
  },
);

test('a normal or unset address shows no lock indicator', () => {
  renderInformation({
    addresses: [
      { components: [{ kind: 'locality', value: 'Springfield' }], sensitivity: 'normal' },
      { components: [{ kind: 'locality', value: 'Shelbyville' }] },
    ],
  });
  expect(within(fieldRow('Address')).queryByRole('img', { name: /withheld/ })).toBeNull();
});

test('a raw link (Card.Links) is directly tappable, plus a copy action', () => {
  renderInformation(
    { links: [{ uri: 'https://example.com/profile', contexts: ['home'] }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['links']) },
  );
  const row = fieldRow('Websites');
  const link = within(row).getByText(/https:\/\/example\.com\/profile/);
  expect(link.closest('a')).toHaveAttribute('href', 'https://example.com/profile');
  expect(within(row).getByLabelText(/^Copy Websites /)).toBeInTheDocument();
});

test('a social profile with no resolvable link renders as text with a copy action only', () => {
  renderInformation(
    { socialProfiles: [{ service: 'SomeUnknownService', user: 'alice' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  const row = fieldRow('Social Profiles');
  const text = within(row).getByText(/SomeUnknownService: alice/);
  expect(text.closest('a')).toBeNull();
  expect(within(row).getByLabelText(/^Copy Social Profiles /)).toBeInTheDocument();
});

// The "happy path" the registry exists for at all: a handle actually
// resolves to a working link once the user's LinkFieldType registry has a
// matching entry -- everything above this point only exercises the "no
// match" fallback.
test('a social profile resolves through the LinkFieldType registry to a working link', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'whatsapp-id',
      name: 'WhatsApp',
      protocol: 'https://wa.me/{value}',
      category: 'messaging',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { socialProfiles: [{ service: 'WhatsApp', user: '15551234567' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  expect(getLinkFieldTypes).toHaveBeenCalled();
  const row = fieldRow('Social Profiles');
  await waitFor(() => {
    const link = within(row).getByText(/WhatsApp: 15551234567/);
    expect(link.closest('a')).toHaveAttribute('href', 'https://wa.me/15551234567');
  });
});

test('a Twitter/alice row renders as an x.com link with the registry icon', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'x-twitter-id',
      name: 'X/Twitter',
      protocol: 'https://x.com/{value}',
      category: 'social',
      icon: 'mdiTwitter',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { socialProfiles: [{ service: 'Twitter', user: 'alice' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  const row = fieldRow('Social Profiles');
  await waitFor(() => {
    const link = within(row)
      .getByText(/Twitter: alice/)
      .closest('a');
    expect(link).toHaveAttribute('href', 'https://x.com/alice');
    const iconPath = link?.parentElement?.querySelector('svg path');
    expect(iconPath?.getAttribute('d')).toBe(resolveLinkFieldTypeIcon('mdiTwitter'));
    expect(iconPath?.getAttribute('d')).not.toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  });
});

// Issue #3886: contact detail resolves icons from the shared generated set.
test('a social profile with a shared-set icon renders its generated path', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'mastodon-id',
      name: 'Mastodon',
      protocol: 'https://mastodon.social/@{value}',
      category: 'social',
      icon: 'mdiMastodon',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { socialProfiles: [{ service: 'Mastodon', user: 'alice' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  const row = fieldRow('Social Profiles');
  await waitFor(() => {
    const link = within(row)
      .getByText(/Mastodon: alice/)
      .closest('a');
    expect(link).toHaveAttribute('href', 'https://mastodon.social/@alice');
    const iconPath = link?.parentElement?.querySelector('svg path');
    expect(iconPath?.getAttribute('d')).toBe(LINK_FIELD_TYPE_ICON_PATHS.mdiMastodon);
    expect(iconPath?.getAttribute('d')).not.toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  });
});

test.each(['mdiTumblr', 'junk', '', undefined])(
  'a social profile with unknown icon %j renders the fallback path',
  async (icon) => {
    vi.mocked(getLinkFieldTypes).mockResolvedValue([
      {
        id: 'x-id',
        name: 'X',
        protocol: 'https://x.com/{value}',
        category: 'social',
        icon,
        is_default: true,
        position: 0,
        created_at: '',
        updated_at: '',
      },
    ]);
    renderInformation(
      { socialProfiles: [{ service: 'X', user: 'alice' }] },
      {},
      { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
    );
    const row = fieldRow('Social Profiles');
    await waitFor(() => {
      const link = within(row)
        .getByText(/X: alice/)
        .closest('a');
      expect(link).toHaveAttribute('href', 'https://x.com/alice');
      const iconPath = link?.parentElement?.querySelector('svg path');
      expect(iconPath?.getAttribute('d')).toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
    });
  },
);

// T34 finding: the registry fetch must not fire for accounts that never
// enable the fields it resolves -- socialProfiles/otherOnlineServices are
// both off by default (DEFAULT_ENABLED_CONTACT_FIELDS), and
// ListLinkFieldTypes lazily seeds 19 rows on a user's first call, so an
// unconditional fetch would be a write on every contact-page view for the
// common case.
test('does not fetch the LinkFieldType registry when neither social field is enabled', () => {
  renderInformation({ phones: [{ number: '+15551234567', features: ['cell'] }] });
  expect(getLinkFieldTypes).not.toHaveBeenCalled();
});

// --- T44: the LinkFieldType registry reaches the editors ---

// IMPP now renders through the same registry-aware display path Social
// Profiles uses (OnlineServiceEditor + renderOnlineServices), so a full-URI
// entry still links directly and a bare handle with a registry service can
// resolve the way the other two fields do.
test('an IMPP entry with a full URI links directly and is copyable', async () => {
  renderInformation(
    { imppAddresses: [{ service: 'WhatsApp', uri: 'xmpp:alice@example.com' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['imppAddresses']) },
  );
  const row = fieldRow('Instant messaging');
  const link = within(row).getByText(/xmpp:alice@example\.com/);
  expect(link.closest('a')).toHaveAttribute('href', 'xmpp:alice@example.com');
  expect(within(row).getByLabelText(/^Copy Instant messaging /)).toBeInTheDocument();
});

// Issue #3884: the IMPP editor renders the same Service, URI and Username
// fields as social profiles, so a handle can be stored canonically in user.
// A pre-existing entry imported with no Service value must round-trip unchanged.
test('the IMPP editor shows Service, URI and Username and preserves a pre-existing entry', async () => {
  const { onUpdateCard } = renderInformation(
    { imppAddresses: [{ uri: 'xmpp:alice@example.com' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['imppAddresses']) },
  );
  const row = fieldRow('Instant messaging');
  fireEvent.click(within(row).getByLabelText(/^Edit\b/));

  expect(screen.getByRole('combobox', { name: 'Service' })).toBeInTheDocument();
  expect(screen.getByLabelText('URI')).toHaveValue('xmpp:alice@example.com');
  expect(screen.getByLabelText('Username')).toHaveValue('');

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(onUpdateCard).toHaveBeenCalledWith({ imppAddresses: [{ uri: 'xmpp:alice@example.com' }] });
});

test('the IMPP editor service menu lists only messaging link field types', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'whatsapp-id',
      name: 'WhatsApp',
      protocol: 'https://wa.me/{value}',
      category: 'messaging',
      icon: 'mdiWhatsapp',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
    {
      id: 'instagram-id',
      name: 'Instagram',
      protocol: 'https://instagram.com/{value}',
      category: 'social',
      icon: 'mdiInstagram',
      is_default: true,
      position: 1,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { imppAddresses: [{ uri: 'xmpp:alice@example.com' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['imppAddresses']) },
  );
  const row = fieldRow('Instant messaging');
  fireEvent.click(within(row).getByLabelText(/^Edit\b/));

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Service' }));
  await waitFor(() => expect(getLinkFieldTypes).toHaveBeenCalled());
  expect(await screen.findByRole('option', { name: 'WhatsApp' })).toBeInTheDocument();
  expect(screen.queryByRole('option', { name: 'Instagram' })).toBeNull();
});

test('an IMPP user handle with surrounding whitespace links and shows the matching icon', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'whatsapp-id',
      name: 'WhatsApp',
      protocol: 'https://wa.me/{value}',
      category: 'messaging',
      icon: 'mdiWhatsapp',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
    {
      id: 'instagram-id',
      name: 'Instagram',
      protocol: 'https://instagram.com/{value}',
      category: 'social',
      icon: 'mdiInstagram',
      is_default: true,
      position: 1,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { imppAddresses: [{ service: 'whatsapp ', user: '15551234567' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['imppAddresses']) },
  );
  const row = fieldRow('Instant messaging');
  await waitFor(() => {
    const link = within(row)
      .getByText(/15551234567/)
      .closest('a');
    expect(link).toHaveAttribute('href', 'https://wa.me/15551234567');
    const iconPath = link?.parentElement?.querySelector('svg path');
    expect(iconPath?.getAttribute('d')).toBe(resolveLinkFieldTypeIcon('mdiWhatsapp'));
    expect(iconPath?.getAttribute('d')).not.toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  });
});

test('a legacy IMPP handle stored in uri still resolves to a link', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'whatsapp-id',
      name: 'WhatsApp',
      protocol: 'https://wa.me/{value}',
      category: 'messaging',
      icon: 'mdiWhatsapp',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
    },
  ]);
  renderInformation(
    { imppAddresses: [{ service: 'WhatsApp', uri: '15551234567' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['imppAddresses']) },
  );
  const row = fieldRow('Instant messaging');
  await waitFor(() => {
    const link = within(row)
      .getByText(/WhatsApp: 15551234567/)
      .closest('a');
    expect(link).toHaveAttribute('href', 'https://wa.me/15551234567');
  });
});

// The Social Profiles editor receives the registry: its service Autocomplete
// offers the user's registry entries (with icons) once the fetch lands.
test('the Social Profiles editor offers the registry as service Autocomplete options with icons', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    {
      id: 'instagram-id',
      name: 'Instagram',
      protocol: 'https://instagram.com/{value}',
      category: 'social',
      is_default: true,
      position: 0,
      created_at: '',
      updated_at: '',
      icon: 'mdiInstagram',
    },
  ]);
  renderInformation(
    { socialProfiles: [{ uri: 'https://instagram.com/janedoe' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  const row = fieldRow('Social Profiles');
  fireEvent.click(within(row).getByLabelText(/^Edit\b/));

  const serviceInput = screen.getByRole('combobox', { name: 'Service' });
  fireEvent.mouseDown(serviceInput);
  await waitFor(() => expect(getLinkFieldTypes).toHaveBeenCalled());
  const option = await screen.findByRole('option', { name: 'Instagram' });
  const iconPath = option.querySelector('svg path');
  expect(iconPath?.getAttribute('d')).toBe(resolveLinkFieldTypeIcon('mdiInstagram'));
});

// --- T34 regression: adding action buttons must not change the save round trip ---

test('editing and saving a phone unchanged still round-trips through the same adapter shape', async () => {
  const { onUpdateCard } = renderInformation({
    phones: [{ number: '+15551234567', features: ['cell'] }],
  });
  const row = fieldRow('Phone');
  fireEvent.click(within(row).getByLabelText(/^Edit\b/));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(onUpdateCard).toHaveBeenCalledTimes(1);
  // contexts is re-derived from type (itself derived from features[0]) by
  // the pre-existing cardPhonesToValues/valuesToCardPhones round trip --
  // unrelated to T34's display changes, just the adapter's own behavior.
  expect(onUpdateCard).toHaveBeenCalledWith({
    phones: [
      {
        number: '+15551234567',
        features: ['cell'],
        contexts: ['cell'],
        pref: undefined,
        label: undefined,
      },
    ],
  });
});

// --- T74: two-column field grid at lg+ ---
//
// jsdom does no layout and MUI's responsive sx values only become real CSS
// (inside media queries) in a <style> tag, so the layout itself is verified
// by the Playwright spec (which measures actual positions). These tests pin
// the CSS emission the layout depends on: the grid container's two-column
// template at lg+ (single column below), and the full-width span on the
// multi-line / wide fields. They use the same style-text inspection the T28
// wrapping test above already relies on.

function allStyles(): string {
  return Array.from(document.head.querySelectorAll('style'))
    .map((s) => s.textContent)
    .join('\n');
}

// The rules MUI generates for a responsive sx value (e.g.
// gridTemplateColumns: { xs: '1fr', lg: 'repeat(2, 1fr)' }) are wrapped in
// @media (min-width:<bp>) blocks, one per line; pull one breakpoint's worth
// out so an assertion can tell the two-column template (lg+ = 1200px) apart
// from the base single-column one (0px).
function mediaRules(styles: string, minWidth: string): string {
  return styles
    .split('\n')
    .filter((line) => line.startsWith(`@media (min-width:${minWidth})`))
    .join('\n');
}

test('lays the field groups out in two columns at lg+ (T74 Level 1)', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  // T88: minmax(0, 1fr) tracks, not a bare 1fr -- see the grid's own comment.
  expect(mediaRules(allStyles(), '1200px')).toContain('repeat(2, minmax(0, 1fr))');
});

test('keeps a single column below lg (T74 Level 1)', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  const base = mediaRules(allStyles(), '0px');
  expect(base).toContain('grid-template-columns:1fr');
  // The two-column template must stay gated to lg+, never in the base rules.
  expect(base).not.toContain('repeat(2, minmax(0, 1fr))');
});

test('section headings span both columns so dividers stay full-width (T74)', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  expect(mediaRules(allStyles(), '1200px')).toContain('grid-column:1/-1');
});

test('multi-line / wide fields span both columns at lg+ (T74)', () => {
  // Card notes is wrapped in ContactInformation's FullSpanField span; a plain
  // row like birthday must stay half-width.
  renderInformation({ notes: [{ note: 'Loves hiking' }] });
  expect(mediaRules(allStyles(), '1200px')).toContain('grid-column:1/-1');
});

// T74 trap: EditableField's value box must be allowed to shrink below its
// content's min-width (a flex child defaults to min-width: auto), or a long
// unbroken value could force its column wider than 1fr and blow out the
// two-column layout. EditableArrayField's equivalent box already carried
// minWidth: 0; this pins the EditableField half of the fix.
test('EditableField value boxes shrink below content min-width (T74 trap)', () => {
  renderInformation({ phones: [{ number: '+15551234567' }] });
  expect(allStyles()).toContain('min-width:0');
});

// --- T88: full-span holes around pronouns, How We Met, Additional Info ---
//
// The coarse "does the document contain grid-column:1/-1 anywhere" checks
// above can't tell one field's span from another's -- section headings and
// cardNotes is unconditionally full-span, so that string
// is always present regardless of what this ticket changed. These tests
// instead extract the actual full-span class name(s) from the stylesheet and
// walk up from a specific field's own text node to see whether one of its
// ancestors carries one.

// Every lg-breakpoint rule of the shape ".cssClass{grid-column:1/-1;}" --
// i.e. every class FullSpanField (or SectionHeading) actually produced.
function fullSpanClassNames(styles: string): Set<string> {
  const lg = mediaRules(styles, '1200px');
  const names = new Set<string>();
  for (const m of lg.matchAll(/\.([\w-]+)\{[^}]*grid-column:1\/-1[^}]*\}/g)) {
    names.add(m[1]);
  }
  return names;
}

// Climbs from el looking for a full-span class within a bounded number of
// ancestors -- bounded rather than pinned to an exact depth so this doesn't
// need to hard-code either component's internal DOM nesting.
function hasFullSpanAncestor(el: Element, fullSpanClasses: Set<string>, maxDepth = 8): boolean {
  let node: Element | null = el;
  for (let i = 0; i < maxDepth && node; i++) {
    if ([...node.classList].some((c) => fullSpanClasses.has(c))) return true;
    node = node.parentElement;
  }
  return false;
}

test('pronouns is full-span only while editing, not in read mode (T88)', () => {
  renderInformation({ speakToAs: { pronouns: [{ pronouns: 'she/her' }], grammaticalGenders: [] } });

  // Enter edit mode first so emotion has injected the full-span rule. If the
  // class set were empty, both assertions below would be vacuous (the
  // shuffled-order failure #2829 was the positive half of this).
  fireEvent.click(within(fieldRow('Pronouns & Grammatical Gender')).getByLabelText(/^Edit\b/));
  const classes = fullSpanClassNames(allStyles());
  expect(classes.size).toBeGreaterThan(0);

  const cancelButton = screen.getByRole('button', { name: 'Cancel' });
  expect(hasFullSpanAncestor(cancelButton, classes)).toBe(true);

  fireEvent.click(cancelButton);
  const readLabel = screen.getByText('Pronouns & Grammatical Gender');
  expect(hasFullSpanAncestor(readLabel, classes)).toBe(false);
});

test('entering edit mode on pronouns does not reorder the fields above it (T88)', () => {
  renderInformation({ speakToAs: { pronouns: [{ pronouns: 'she/her' }], grammaticalGenders: [] } });
  const genderLabelBefore = screen.getByText('Gender');
  fireEvent.click(within(fieldRow('Pronouns & Grammatical Gender')).getByLabelText(/^Edit\b/));
  // Gender is unrelated to pronouns' own editing state -- still present,
  // same node, not reflowed elsewhere.
  expect(screen.getByText('Gender')).toBe(genderLabelBefore);
});

test('How We Met and Additional Information are not full-span -- they sit side by side (T88)', () => {
  renderInformation({}, { how_we_met: 'At a conference', contact_information: 'Prefers email' });
  const classes = fullSpanClassNames(allStyles());

  expect(hasFullSpanAncestor(screen.getByText('How We Met'), classes)).toBe(false);
  expect(hasFullSpanAncestor(screen.getByText('Additional Information'), classes)).toBe(false);
});

test('card notes stay full-span (T88)', () => {
  // cardNotes is not in DEFAULT_ENABLED_CONTACT_FIELDS, unlike every other
  // field this file exercises -- must opt in explicitly.
  renderInformation(
    { notes: [{ note: 'Loves hiking' }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['cardNotes']) },
  );
  const classes = fullSpanClassNames(allStyles());

  expect(hasFullSpanAncestor(screen.getByText('Notes (vCard)'), classes)).toBe(true);
});

// --- ADR 0031 amendment (issue #1286 follow-up): draft geocoding -----------
// "Find coordinates" returns a coordinate WITHOUT storing it; it lives in the
// editor's draft until Save, so Cancel/Discard must revert it. The old route
// wrote straight to the database, so a lookup made mid-edit survived Discard.

const addressRowCard: Card = {
  addresses: [{ components: [{ kind: 'locality', value: 'Springfield' }] }],
};
const addressOptions = {
  enabledFields: new Set<ContactFieldKey>(['addresses']),
  contactId: 7,
};

function openAddressEditor() {
  fireEvent.click(within(fieldRow('Address')).getByLabelText(/^Edit\b/));
}

test('a coordinate found mid-edit is persisted only by Save', async () => {
  vi.mocked(geocodeDraft).mockResolvedValue({ coordinates: 'geo:39.78,-89.65', cached: false });
  const onUpdateCard = vi.fn(async () => {});
  renderInformation(addressRowCard, {}, { ...addressOptions, onUpdateCard });

  openAddressEditor();
  fireEvent.click(screen.getByRole('button', { name: 'Find coordinates' }));
  await waitFor(() =>
    expect(screen.getByLabelText('Coordinates (latitude, longitude)')).toHaveValue('39.78, -89.65'),
  );
  expect(onUpdateCard).not.toHaveBeenCalled();

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onUpdateCard).toHaveBeenCalledTimes(1));
  expect(onUpdateCard).toHaveBeenCalledWith(
    { addresses: [expect.objectContaining({ coordinates: 'geo:39.78,-89.65' })] },
    expect.anything(),
  );
});

test('Cancel discards a coordinate found mid-edit and persists nothing', async () => {
  vi.mocked(geocodeDraft).mockResolvedValue({ coordinates: 'geo:39.78,-89.65', cached: false });
  const onUpdateCard = vi.fn(async () => {});
  renderInformation(addressRowCard, {}, { ...addressOptions, onUpdateCard });

  openAddressEditor();
  fireEvent.click(screen.getByRole('button', { name: 'Find coordinates' }));
  await waitFor(() =>
    expect(screen.getByLabelText('Coordinates (latitude, longitude)')).toHaveValue('39.78, -89.65'),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(onUpdateCard).not.toHaveBeenCalled();

  // Re-opening the editor shows the stored (coordinate-less) address again.
  openAddressEditor();
  expect(screen.getByLabelText('Coordinates (latitude, longitude)')).toHaveValue('');
});

// ADR 0043 decision 3 / issue #2301: a primary place link projects an address
// whose id is `ent-<linkId>`. It carries a "from <entity>" chip and is not part
// of the editable address list, so saving the contact's own addresses can never
// write it back as the contact's value.
test('a projected address shows its source chip and stays out of the address editor', async () => {
  const card: Card = {
    addresses: [
      { id: 'own-1', components: [{ kind: 'locality', value: 'Bern' }] },
      { id: 'ent-l1', components: [{ kind: 'locality', value: 'Springfield' }] },
    ],
  };
  const onUpdateCard = vi.fn(async () => {});
  renderInformation(
    card,
    {},
    {
      onUpdateCard,
      enabledFields: new Set<ContactFieldKey>(['addresses']),
      entityLinks: [{ id: 'l1', entity_id: 'e1', entity_name: 'Cabin' } as ContactEntityLink],
    },
  );
  const row = within(fieldRow('Address'));
  expect(row.getByText('Bern')).toBeInTheDocument();
  expect(screen.getByText('Springfield')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'from Cabin' })).toHaveAttribute('href', '/entities/e1');

  // Editing opens only the contact's own address; the projected one is not an input.
  fireEvent.click(row.getByLabelText(/^Edit\b/));
  expect(screen.getAllByLabelText(/City/).length).toBe(1);
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onUpdateCard).toHaveBeenCalled());
  const [patch] = onUpdateCard.mock.calls[0] as unknown as [Partial<Card>];
  expect(patch.addresses?.map((a) => a.id)).toEqual(['own-1']);
});

// #2681: a private email/phone context (the neutral vocabulary's counterpart of
// "home") was shown as the raw token "(private)" in every language.
test('a private context is translated, not shown as the raw token', async () => {
  renderInformation({ emails: [{ address: 'a@example.com', contexts: ['private'] }] });
  expect(screen.getByText(/a@example\.com \(Private\)/)).toBeInTheDocument();
  cleanup();
  await i18n.changeLanguage('de');
  try {
    renderInformation({ emails: [{ address: 'a@example.com', contexts: ['private'] }] });
    expect(screen.getByText(/a@example\.com \(Privat\)/)).toBeInTheDocument();
    expect(screen.queryByText(/\(private\)/)).not.toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('an unknown context is still shown as typed', () => {
  renderInformation({ emails: [{ address: 'a@example.com', contexts: ['pager'] }] });
  expect(screen.getByText(/a@example\.com \(pager\)/)).toBeInTheDocument();
});

// Issue #2681: a context token rendered as a raw English word ("(private)").
test('an online service context is shown as its label, not the raw token', () => {
  renderInformation(
    { socialProfiles: [{ service: 'SomeUnknownService', user: 'alice', contexts: ['private'] }] },
    {},
    { enabledFields: new Set<ContactFieldKey>(['socialProfiles']) },
  );
  const row = fieldRow('Social Profiles');
  expect(within(row).getByText(/\(Private\)/)).toBeInTheDocument();
  expect(within(row).queryByText(/\(private\)/)).toBeNull();
});

// #3204: address layout by countryCode, phone display via the lazy formatter.
test('an address is laid out by its countryCode, with the copy value matching', () => {
  renderInformation({
    addresses: [
      {
        components: [
          { kind: 'name', value: '5 Rue de Rivoli' },
          { kind: 'locality', value: 'Paris' },
          { kind: 'postcode', value: '75001' },
          { kind: 'country', value: 'France' },
        ],
        countryCode: 'FR',
      },
    ],
  });
  const row = fieldRow('Address');
  expect(within(row).getByText('5 Rue de Rivoli, 75001 Paris, France')).toBeInTheDocument();
});

test("an address with no known country keeps today's order", () => {
  renderInformation({
    addresses: [
      {
        components: [
          { kind: 'name', value: 'S' },
          { kind: 'locality', value: 'C' },
          { kind: 'postcode', value: 'P' },
        ],
      },
    ],
  });
  expect(within(fieldRow('Address')).getByText('S, C, P')).toBeInTheDocument();
});

test('a +-prefixed phone is formatted after the chunk loads; tel: keeps the stored value', async () => {
  renderInformation({ phones: [{ number: '+14155552671' }, { number: '555-1234' }] });
  const row = fieldRow('Phone');
  expect(await within(row).findByText('+1 415 555 2671')).toBeInTheDocument();
  expect(within(row).getByText('+1 415 555 2671').closest('a')).toHaveAttribute(
    'href',
    'tel:+14155552671',
  );
  expect(within(row).getByText('555-1234')).toBeInTheDocument();
});
