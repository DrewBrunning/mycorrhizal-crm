import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import {
  createLinkFieldType,
  deleteLinkFieldType,
  getLinkFieldTypes,
  type LinkFieldType,
  reorderLinkFieldTypes,
  updateLinkFieldType,
} from '../api/linkFieldTypes';
import { SnackbarProvider } from '../context/SnackbarContext';
import { LINK_FIELD_TYPE_ICON_FALLBACK, LINK_FIELD_TYPE_ICON_OPTIONS } from '../linkFieldTypeIcons';
import { LINK_FIELD_TYPE_ICON_PATHS } from '../linkFieldTypeIcons.generated';
import { UserFacingError } from '../utils/userFacingError';
import LinkFieldTypesSettings from './LinkFieldTypesSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('../api/linkFieldTypes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/linkFieldTypes')>();
  return {
    ...actual,
    getLinkFieldTypes: vi.fn(),
    createLinkFieldType: vi.fn(),
    updateLinkFieldType: vi.fn(),
    deleteLinkFieldType: vi.fn(),
    reorderLinkFieldTypes: vi.fn(),
  };
});

function linkFieldType(overrides: Partial<LinkFieldType> = {}): LinkFieldType {
  return {
    id: '1',
    name: 'WhatsApp',
    protocol: 'https://wa.me/{value}',
    category: 'messaging',
    is_default: true,
    position: 0,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

function renderSettings() {
  return render(
    <SnackbarProvider>
      <LinkFieldTypesSettings />
    </SnackbarProvider>,
  );
}

beforeEach(() => {
  vi.mocked(getLinkFieldTypes).mockReset();
  vi.mocked(createLinkFieldType).mockReset();
  vi.mocked(updateLinkFieldType).mockReset();
  vi.mocked(deleteLinkFieldType).mockReset();
  vi.mocked(reorderLinkFieldTypes).mockReset();
});

test('shows the empty state when there are no link field types', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());
});

test('uses the sentence-case Link types naming on the page and add dialog', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();

  await waitFor(() =>
    expect(screen.getByRole('heading', { name: 'Link types' })).toBeInTheDocument(),
  );
  const addButton = screen.getByRole('button', { name: 'Add link type' });
  expect(addButton).toBeInTheDocument();

  fireEvent.click(addButton);
  expect(screen.getByRole('heading', { name: 'Add link type' })).toBeInTheDocument();
});

test('lists a link field type under its category, flagging seeded defaults', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ name: 'WhatsApp', category: 'messaging' }),
  ]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('WhatsApp')).toBeInTheDocument());
  // #2536: registry values are data -- a brand name and a protocol template
  // must never be pseudo-localized. Both markers are the e2e scan's contract.
  expect(screen.getByText('WhatsApp')).toHaveAttribute('data-user-content');
  expect(screen.getByText('https://wa.me/{value}')).toHaveAttribute('data-user-content');
  expect(screen.getByText('Messaging')).toBeInTheDocument();
  expect(screen.getByText('Default')).toBeInTheDocument();
});

test('a user-added type with no is_default flag shows no Default badge', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ name: 'Custom', is_default: false }),
  ]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('Custom')).toBeInTheDocument());
  expect(screen.queryByText('Default')).toBeNull();
});

test('creating a link field type posts the form', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  vi.mocked(createLinkFieldType).mockResolvedValue(
    linkFieldType({ id: '9', name: 'Custom Chat', category: 'other', is_default: false }),
  );

  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Custom Chat' } });
  fireEvent.change(screen.getByLabelText('Link Template'), {
    target: { value: 'https://example.com/{value}' },
  });

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createLinkFieldType).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'Custom Chat',
        protocol: 'https://example.com/{value}',
        category: 'messaging',
      }),
    ),
  );
});

test('editing a link field type prefills the form and saves via update, preserving is_default', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: '4', name: 'Discord', protocol: '' }),
  ]);
  vi.mocked(updateLinkFieldType).mockResolvedValue(
    linkFieldType({ id: '4', name: 'Discord', protocol: 'https://discord.com/users/{value}' }),
  );

  renderSettings();
  await waitFor(() => expect(screen.getByText('Discord')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Discord'));
  const protocolInput = screen.getByLabelText('Link Template') as HTMLInputElement;
  expect(protocolInput.value).toBe('');

  fireEvent.change(protocolInput, { target: { value: 'https://discord.com/users/{value}' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateLinkFieldType).toHaveBeenCalledWith(
      '4',
      expect.objectContaining({ name: 'Discord', protocol: 'https://discord.com/users/{value}' }),
    ),
  );
});

test('deleting a link field type requires confirmation', async () => {
  vi.mocked(getLinkFieldTypes)
    .mockResolvedValueOnce([linkFieldType({ id: '6', name: 'To Delete' })])
    .mockResolvedValueOnce([]); // the post-delete refresh
  vi.mocked(deleteLinkFieldType).mockResolvedValue(undefined);

  renderSettings();
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Delete To Delete'));
  expect(deleteLinkFieldType).not.toHaveBeenCalled();
  expect(screen.getByText('Delete link type')).toBeInTheDocument();

  fireEvent.click(screen.getAllByRole('button', { name: /^delete$/i }).slice(-1)[0]);

  await waitFor(() => expect(deleteLinkFieldType).toHaveBeenCalledWith('6'));
  await waitFor(() => expect(screen.queryByText('To Delete')).not.toBeInTheDocument());
});

test('moving a type down persists the swapped order within its category', async () => {
  const first = linkFieldType({ id: 'a', name: 'Signal', category: 'messaging', position: 0 });
  const second = linkFieldType({ id: 'b', name: 'Telegram', category: 'messaging', position: 1 });
  vi.mocked(getLinkFieldTypes).mockResolvedValue([first, second]);
  vi.mocked(reorderLinkFieldTypes).mockResolvedValue([
    { ...second, position: 0 },
    { ...first, position: 1 },
  ]);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Signal')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Move Signal down'));

  await waitFor(() => expect(reorderLinkFieldTypes).toHaveBeenCalledWith(['b', 'a']));
});

test('a failed reorder is reported without an unhandled page error', async () => {
  const unhandled = vi.fn();
  process.on('unhandledRejection', unhandled);
  try {
    const first = linkFieldType({ id: 'a', name: 'Signal', category: 'messaging', position: 0 });
    const second = linkFieldType({ id: 'b', name: 'Telegram', category: 'messaging', position: 1 });
    vi.mocked(getLinkFieldTypes).mockResolvedValue([first, second]);
    vi.mocked(reorderLinkFieldTypes).mockRejectedValue(new UserFacingError('conflict'));

    renderSettings();
    await waitFor(() => expect(screen.getByText('Signal')).toBeInTheDocument());

    fireEvent.click(screen.getByLabelText('Move Signal down'));

    await waitFor(() => expect(screen.getByText('conflict')).toBeInTheDocument());
    // Let any unhandled rejection surface before asserting none did (#3333).
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(unhandled).not.toHaveBeenCalled();
    expect(screen.getByText('Signal')).toBeInTheDocument();
  } finally {
    process.off('unhandledRejection', unhandled);
  }
});

test('the first item in a category cannot move further up', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: 'a', name: 'Signal', position: 0 }),
  ]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Signal')).toBeInTheDocument());

  expect(screen.getByLabelText('Move Signal up')).toBeDisabled();
  expect(screen.getByLabelText('Move Signal down')).toBeDisabled();
});

// Issue #3873: the add/edit dialog previews what a template resolves to.
test('shows a live preview for a template containing {value}', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'X' } });
  const protocolField = screen.getByLabelText('Link Template');

  fireEvent.change(protocolField, { target: { value: 'https://x.com/{value}' } });
  expect(screen.getByText('Example: https://x.com/alice')).toBeInTheDocument();
  expect(protocolField).not.toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  // Every {value} occurrence is substituted, like resolveOnlineServiceLink.
  fireEvent.change(protocolField, { target: { value: 'https://x.com/{value}?ref={value}' } });
  expect(screen.getByText('Example: https://x.com/alice?ref=alice')).toBeInTheDocument();
});

test('warns and disables Save when adding a template without {value}', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Broken' } });
  fireEvent.change(screen.getByLabelText('Link Template'), {
    target: { value: 'https://x.com/' },
  });

  expect(
    screen.getByText('Add {value} where the username goes, or this type will never link.'),
  ).toBeInTheDocument();
  expect(screen.getByLabelText('Link Template')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
});

test('warns and disables Save when an edit changes a valid template to one without {value}', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: '4', name: 'Valid', protocol: 'https://x.com/{value}' }),
  ]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Valid')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Valid'));
  expect(screen.getByText('Example: https://x.com/alice')).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Link Template'), {
    target: { value: 'https://x.com/' },
  });
  expect(
    screen.getByText('Add {value} where the username goes, or this type will never link.'),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
});

test('an unchanged stored template without {value} warns but still saves an unrelated edit', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: '4', name: 'Legacy', protocol: 'https://x.com/' }),
  ]);
  vi.mocked(updateLinkFieldType).mockResolvedValue(
    linkFieldType({
      id: '4',
      name: 'Legacy',
      protocol: 'https://x.com/',
      category: 'social',
      is_default: false,
    }),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('Legacy')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Legacy'));
  expect(
    screen.getByText('Add {value} where the username goes, or this type will never link.'),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  fireEvent.mouseDown(screen.getByLabelText('Category *'));
  fireEvent.click(screen.getByRole('option', { name: 'Social' }));
  expect(
    screen.getByText('Add {value} where the username goes, or this type will never link.'),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() =>
    expect(updateLinkFieldType).toHaveBeenCalledWith(
      '4',
      expect.objectContaining({ protocol: 'https://x.com/', category: 'social' }),
    ),
  );
});

test('changing a stored template without {value} to another invalid template disables Save', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: '4', name: 'Legacy', protocol: 'https://x.com/' }),
  ]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Legacy')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Legacy'));
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  fireEvent.change(screen.getByLabelText('Link Template'), {
    target: { value: 'https://x.com/u/' },
  });
  expect(
    screen.getByText('Add {value} where the username goes, or this type will never link.'),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
});

test('shows an unsafe-template error and disables Save for a dangerous scheme', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Unsafe' } });
  fireEvent.change(screen.getByLabelText('Link Template'), {
    target: { value: 'javascript:alert(1)//{value}' },
  });

  expect(screen.getByText("This link template isn't allowed.")).toBeInTheDocument();
  expect(screen.getByLabelText('Link Template')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
});

test('an empty template shows the existing help without error and still allows Save', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Later' } });

  expect(screen.getByText(/A URL with \{value\} in place of the handle/)).toBeInTheDocument();
  expect(screen.getByLabelText('Link Template')).not.toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();

  // Clearing a template that was briefly invalid returns to the clean state.
  const protocolField = screen.getByLabelText('Link Template');
  fireEvent.change(protocolField, { target: { value: 'https://x.com/' } });
  expect(screen.getByRole('button', { name: /^save$/i })).toBeDisabled();
  fireEvent.change(protocolField, { target: { value: '' } });
  expect(screen.getByText(/A URL with \{value\} in place of the handle/)).toBeInTheDocument();
  expect(screen.queryByText(/Add \{value\} where/)).toBeNull();
  expect(screen.getByRole('button', { name: /^save$/i })).toBeEnabled();
});

test("flags rows with no working {value} template with a Won't link chip", async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({ id: 'a', name: 'Discord', protocol: '', category: 'messaging' }),
    linkFieldType({
      id: 'b',
      name: 'WhatsApp',
      protocol: 'https://wa.me/{value}',
      category: 'messaging',
      position: 1,
    }),
    linkFieldType({
      id: 'c',
      name: 'Broken',
      protocol: 'https://x.com/',
      category: 'social',
      is_default: false,
      position: 2,
    }),
  ]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Discord')).toBeInTheDocument());

  const discordRow = screen.getByText('Discord').closest('li') as HTMLElement;
  const whatsappRow = screen.getByText('WhatsApp').closest('li') as HTMLElement;
  const brokenRow = screen.getByText('Broken').closest('li') as HTMLElement;

  expect(within(discordRow).getByText("Won't link")).toBeInTheDocument();
  expect(within(brokenRow).getByText("Won't link")).toBeInTheDocument();
  expect(within(whatsappRow).queryByText("Won't link")).toBeNull();
});

// Issue #3886: web renders the shared generated icon set and a closed picker.
test('renders shared-set row icons and falls back for unknown or missing icons', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({
      id: 'a',
      name: 'Mastodon',
      protocol: 'https://mastodon.social/@{value}',
      category: 'social',
      icon: 'mdiMastodon',
      is_default: false,
    }),
    linkFieldType({
      id: 'b',
      name: 'Legacy',
      protocol: 'https://x.com/{value}',
      category: 'social',
      icon: 'mdiTumblr',
      is_default: false,
      position: 1,
    }),
    linkFieldType({
      id: 'c',
      name: 'Junk',
      protocol: 'https://x.com/{value}',
      category: 'social',
      icon: 'junk',
      is_default: false,
      position: 2,
    }),
    linkFieldType({
      id: 'd',
      name: 'Empty',
      protocol: 'https://x.com/{value}',
      category: 'social',
      icon: '',
      is_default: false,
      position: 3,
    }),
    linkFieldType({
      id: 'e',
      name: 'Missing',
      protocol: 'https://x.com/{value}',
      category: 'social',
      is_default: false,
      position: 4,
    }),
  ]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Mastodon')).toBeInTheDocument());

  const iconPath = (name: string) =>
    screen.getByText(name).closest('li')?.querySelector('svg path')?.getAttribute('d');

  expect(iconPath('Mastodon')).toBe(LINK_FIELD_TYPE_ICON_PATHS.mdiMastodon);
  expect(iconPath('Mastodon')).not.toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  for (const name of ['Legacy', 'Junk', 'Empty', 'Missing']) {
    expect(iconPath(name)).toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  }
});

test('the icon picker is a closed list of shared icons plus Default link icon', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  const dialog = screen.getByRole('dialog');
  const iconSelect = within(dialog).getByRole('combobox', { name: 'Icon' });

  expect(iconSelect).toHaveTextContent('Default link icon');
  expect(iconSelect.tagName).not.toBe('INPUT');
  expect(within(dialog).queryByRole('textbox', { name: 'Icon' })).toBeNull();
  expect(screen.getByText('Pick an icon from the list.')).toBeInTheDocument();

  fireEvent.mouseDown(iconSelect);
  expect(screen.getAllByRole('option')).toHaveLength(LINK_FIELD_TYPE_ICON_OPTIONS.length + 1);
  expect(screen.getByRole('option', { name: 'Default link icon' })).toBeInTheDocument();
  expect(
    screen
      .getByRole('option', { name: 'Default link icon' })
      .querySelector('svg path')
      ?.getAttribute('d'),
  ).toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  expect(screen.queryByRole('option', { name: /shown as the default icon/i })).toBeNull();

  const instagramOption = screen.getByRole('option', { name: 'mdiInstagram' });
  expect(instagramOption.querySelector('svg path')?.getAttribute('d')).toBe(
    LINK_FIELD_TYPE_ICON_PATHS.mdiInstagram,
  );
  expect(screen.getByRole('option', { name: 'mdiMastodon' })).toBeInTheDocument();
});

test('choosing an icon from the closed list posts its name', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([]);
  vi.mocked(createLinkFieldType).mockResolvedValue(
    linkFieldType({ id: '9', name: 'Custom', category: 'social', icon: 'mdiInstagram' }),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('No link types yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add link type/i }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Custom' } });
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Icon' }));
  fireEvent.click(screen.getByRole('option', { name: 'mdiInstagram' }));

  expect(screen.getByRole('combobox', { name: 'Icon' })).toHaveTextContent('mdiInstagram');
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createLinkFieldType).toHaveBeenCalledWith(
      expect.objectContaining({ name: 'Custom', icon: 'mdiInstagram' }),
    ),
  );
});

test('editing a legacy icon shows it preselected and saves it unchanged', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({
      id: '4',
      name: 'Legacy',
      protocol: 'https://x.com/{value}',
      icon: 'mdiTumblr',
      is_default: false,
    }),
  ]);
  vi.mocked(updateLinkFieldType).mockResolvedValue(
    linkFieldType({
      id: '4',
      name: 'Legacy',
      protocol: 'https://x.com/{value}',
      icon: 'mdiTumblr',
      is_default: false,
    }),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('Legacy')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Legacy'));
  const iconSelect = screen.getByRole('combobox', { name: 'Icon' });
  expect(iconSelect).toHaveTextContent('mdiTumblr — shown as the default icon');
  expect(iconSelect.querySelector('svg path')?.getAttribute('d')).toBe(
    LINK_FIELD_TYPE_ICON_FALLBACK,
  );

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() =>
    expect(updateLinkFieldType).toHaveBeenCalledWith(
      '4',
      expect.objectContaining({ icon: 'mdiTumblr' }),
    ),
  );
});

test('picking another icon replaces a legacy value and drops the legacy option', async () => {
  vi.mocked(getLinkFieldTypes).mockResolvedValue([
    linkFieldType({
      id: '4',
      name: 'Legacy',
      protocol: 'https://x.com/{value}',
      icon: 'mdiTumblr',
      is_default: false,
    }),
  ]);
  vi.mocked(updateLinkFieldType).mockResolvedValue(
    linkFieldType({
      id: '4',
      name: 'Legacy',
      protocol: 'https://x.com/{value}',
      icon: 'mdiInstagram',
      is_default: false,
    }),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('Legacy')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Edit Legacy'));
  const iconSelect = screen.getByRole('combobox', { name: 'Icon' });
  fireEvent.mouseDown(iconSelect);
  expect(
    screen.getByRole('option', { name: 'mdiTumblr — shown as the default icon' }),
  ).toBeInTheDocument();

  fireEvent.click(screen.getByRole('option', { name: 'mdiInstagram' }));
  expect(iconSelect).toHaveTextContent('mdiInstagram');

  fireEvent.mouseDown(iconSelect);
  expect(screen.queryByRole('option', { name: /shown as the default icon/i })).toBeNull();
  fireEvent.keyDown(screen.getByRole('listbox'), { key: 'Escape' });

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await waitFor(() =>
    expect(updateLinkFieldType).toHaveBeenCalledWith(
      '4',
      expect.objectContaining({ icon: 'mdiInstagram' }),
    ),
  );
});
