import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import type { CardOnlineService } from '../api/contacts';
import type { LinkFieldType } from '../api/linkFieldTypes';
import { resolveLinkFieldTypeIcon } from '../linkFieldTypeIcons';
import OnlineServiceEditor from './OnlineServiceEditor';

afterEach(cleanup);

function makeLinkFieldType(name: string, icon: string, id = name.toLowerCase()): LinkFieldType {
  return {
    id,
    name,
    protocol: `https://example.com/u/{value}`,
    category: 'social',
    icon,
    is_default: false,
    position: 0,
    created_at: '',
    updated_at: '',
  };
}

const WHATSAPP = makeLinkFieldType('WhatsApp', 'mdiWhatsapp');
const INSTAGRAM = makeLinkFieldType('Instagram', 'mdiInstagram');
const INSTAGRAM_LINK: LinkFieldType = {
  ...INSTAGRAM,
  protocol: 'https://instagram.com/{value}',
};

const onChange = vi.fn();

function renderEditor(props: Partial<React.ComponentProps<typeof OnlineServiceEditor>> = {}) {
  onChange.mockReset();
  const defaults: React.ComponentProps<typeof OnlineServiceEditor> = {
    label: 'Social Profiles',
    value: [],
    onChange,
  };
  return render(<OnlineServiceEditor {...defaults} {...props} />);
}

// T44 — the registry must reach the editor: the service field is a freeSolo
// Autocomplete sourced from the user's LinkFieldType registry, with each
// option rendering its icon.
test("offers the user's LinkFieldType registry entries as service options with their icons", async () => {
  renderEditor({
    linkFieldTypes: [WHATSAPP, INSTAGRAM],
    value: [{ uri: 'https://example.com/u/alice' }],
  });

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Service' }));

  expect(await screen.findByRole('option', { name: 'WhatsApp' })).toBeInTheDocument();
  expect(screen.getByRole('option', { name: 'Instagram' })).toBeInTheDocument();

  // The dropdown option carries its registry icon, not just the name text.
  const whatsappOption = screen.getByRole('option', { name: 'WhatsApp' });
  const iconPath = whatsappOption.querySelector('svg path');
  expect(iconPath).not.toBeNull();
  expect(iconPath?.getAttribute('d')).toBe(resolveLinkFieldTypeIcon('mdiWhatsapp'));
});

// Selecting a suggested entry stores its canonical registry name.
test('selecting a registry option stores the canonical service name', async () => {
  renderEditor({
    value: [{ uri: 'https://wa.me/15551234567' }],
    linkFieldTypes: [WHATSAPP],
  });

  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Service' }));
  fireEvent.click(await screen.findByRole('option', { name: 'WhatsApp' }));

  expect(onChange).toHaveBeenCalledWith([
    {
      id: undefined,
      uri: 'https://wa.me/15551234567',
      service: 'WhatsApp',
      user: undefined,
      label: undefined,
      contexts: undefined,
      pref: undefined,
    },
  ]);
});

// T44 trap — freeSolo must stay free-solo: an unregistered/one-off service
// name (e.g. "Company Slack") must still be typable and saved exactly like a
// plain text field, never locked to the registry.
test('typing an unregistered service name still saves (freeSolo preserved)', async () => {
  renderEditor({
    value: [{ uri: 'https://example.com/u/alice' }],
    linkFieldTypes: [WHATSAPP],
  });

  fireEvent.change(screen.getByRole('combobox', { name: 'Service' }), {
    target: { value: 'Company Slack' },
  });

  expect(onChange).toHaveBeenCalledWith([
    {
      id: undefined,
      uri: 'https://example.com/u/alice',
      service: 'Company Slack',
      user: undefined,
      label: undefined,
      contexts: undefined,
      pref: undefined,
    },
  ]);
});

// T44 — uriOnly is the IMPP shape: service + address, no separate user/handle.
test('uriOnly renders service and address without the user field', () => {
  renderEditor({ uriOnly: true, value: [{ uri: 'xmpp:alice@example.com' }] });

  expect(screen.getByRole('combobox', { name: 'Service' })).toBeInTheDocument();
  expect(screen.getByLabelText('Address')).toBeInTheDocument();
  expect(screen.queryByLabelText('Username')).toBeNull();
});

// Issue #1725: online-service rows accept either a URL or an address/handle,
// and each input shows which shape it expects.
test('shows a URL example in the URI input and a handle example in the user input', () => {
  renderEditor({ value: [{ uri: '', user: '' }] });

  expect(screen.getByLabelText('URI')).toHaveAttribute('placeholder', 'https://example.com');
  expect(screen.getByLabelText('Username')).toHaveAttribute('placeholder', 'user@server');
});

test('uriOnly shows a handle example in the address input', () => {
  renderEditor({ uriOnly: true, value: [{ uri: '' }] });

  expect(screen.getByLabelText('Address')).toHaveAttribute('placeholder', 'user@server');
});

// Issue #3872: the editor tells the user where a handle will link, and warns
// when a bare handle typed into the URI box will not be tappable.
test('shows a Links to preview under Username when the row resolves to a link', () => {
  renderEditor({
    linkFieldTypes: [INSTAGRAM_LINK],
    value: [{ service: 'Instagram', user: 'alice', uri: '' }],
  });

  expect(screen.getByText('Links to https://instagram.com/alice')).toBeInTheDocument();
});

test('treats a bare handle in URI as a username and shows both hints', () => {
  renderEditor({
    linkFieldTypes: [INSTAGRAM_LINK],
    value: [{ service: 'Instagram', uri: '@alice', user: '' }],
  });

  expect(screen.getByText('Treated as a Instagram username')).toBeInTheDocument();
  expect(screen.getByText('Links to https://instagram.com/alice')).toBeInTheDocument();
});

test('warns that a bare handle in URI is not a link when no service matches a template', () => {
  renderEditor({
    linkFieldTypes: [INSTAGRAM_LINK],
    value: [{ uri: '@alice', user: '' }],
  });

  expect(
    screen.getByText('Not a link. Pick a service so this row is tappable, or enter a full URL.'),
  ).toBeInTheDocument();
  expect(screen.queryByText(/^Links to /)).toBeNull();
});

test('warns that a bare handle is not a link when the matched service has no template', () => {
  renderEditor({
    linkFieldTypes: [{ ...WHATSAPP, protocol: '' }],
    value: [{ service: 'WhatsApp', uri: 'alice', user: '' }],
  });

  expect(
    screen.getByText('Not a link. Pick a service so this row is tappable, or enter a full URL.'),
  ).toBeInTheDocument();
});

test('shows no URI hint for an absolute URI', () => {
  renderEditor({
    linkFieldTypes: [INSTAGRAM_LINK],
    value: [{ uri: 'https://example.com/a' }],
  });

  expect(screen.queryByText(/^Treated as /)).toBeNull();
  expect(screen.queryByText(/^Not a link/)).toBeNull();
});

test('keeps the URI input as type=url and still saves a bare handle', () => {
  renderEditor({ linkFieldTypes: [INSTAGRAM_LINK], value: [{ uri: '@alice' }] });

  const uriInput = screen.getByLabelText('URI');
  expect(uriInput).toHaveAttribute('type', 'url');
  fireEvent.change(uriInput, { target: { value: '@alice2' } });

  expect(onChange).toHaveBeenCalledTimes(1);
  expect(onChange.mock.calls[0][0][0]).toMatchObject({ uri: '@alice2' });
});

test('uriOnly keeps its URI input without handle guidance', () => {
  renderEditor({
    uriOnly: true,
    linkFieldTypes: [INSTAGRAM_LINK],
    value: [{ service: 'Instagram', uri: '@alice' }],
  });

  expect(screen.getByLabelText('Address')).toHaveAttribute('type', 'url');
  expect(screen.queryByText(/^Treated as /)).toBeNull();
  expect(screen.queryByText(/^Not a link/)).toBeNull();
  expect(screen.queryByText(/^Links to /)).toBeNull();
});

// Round-trip safety: editing one field of an existing entry preserves every
// other field (id, user, label, contexts, pref) through the adapter pair.
test('editing preserves the rest of the row (id/user/label/contexts/pref)', () => {
  const value: CardOnlineService[] = [
    {
      id: 'row-1',
      uri: 'xmpp:bob@example.com',
      service: 'WhatsApp',
      user: 'bob',
      label: 'Personal',
      contexts: ['work'],
      pref: 1,
    },
  ];
  renderEditor({ uriOnly: true, value });

  fireEvent.change(screen.getByLabelText('Address'), {
    target: { value: 'xmpp:robert@example.com' },
  });

  expect(onChange).toHaveBeenCalledWith([
    {
      id: 'row-1',
      uri: 'xmpp:robert@example.com',
      service: 'WhatsApp',
      user: 'bob',
      label: 'Personal',
      contexts: ['work'],
      pref: 1,
    },
  ]);
});
