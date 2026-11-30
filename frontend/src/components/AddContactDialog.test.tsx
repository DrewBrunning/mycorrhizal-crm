import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { createMemoryRouter, RouterProvider, useNavigate } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import i18n from '../i18n/config';
import '../i18n/config';
import { addCircleMember, type Circle, createCircle } from '../api/circles';
import { ApiError } from '../api/client';
import { createContactRecord } from '../api/contacts';
import { addContactTag, createTag, type Tag } from '../api/tags';
import { resolveEnabledFields } from '../contactFields';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import { expectValidAriaReferences } from '../testSupport/a11y';
import { expectNoA11yViolations } from '../testSupport/axe';
import { UserFacingError } from '../utils/userFacingError';
import AddContactDialog from './AddContactDialog';

vi.mock('../api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/contacts')>();
  return { ...actual, createContactRecord: vi.fn() };
});

vi.mock('../api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/circles')>();
  return { ...actual, createCircle: vi.fn(), addCircleMember: vi.fn() };
});

vi.mock('../api/tags', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/tags')>();
  return { ...actual, createTag: vi.fn(), addContactTag: vi.fn() };
});

afterEach(cleanup);

beforeEach(() => {
  vi.mocked(createContactRecord).mockReset();
  vi.mocked(createCircle).mockReset();
  vi.mocked(addCircleMember).mockReset();
  vi.mocked(createTag).mockReset();
  vi.mocked(addContactTag).mockReset();
});

function renderDialog(
  overrides: Partial<{ availableCircles: Circle[]; availableTags: Tag[] }> = {},
) {
  return render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AddContactDialog
          open
          onClose={vi.fn()}
          onContactAdded={vi.fn()}
          availableCircles={overrides.availableCircles ?? []}
          availableTags={overrides.availableTags ?? []}
        />
      </SnackbarProvider>
    </DateFormatProvider>,
  );
}

test('shows the Kind dropdown near the top of the form', () => {
  renderDialog();
  expect(screen.getByLabelText('Kind')).toBeInTheDocument();
});

test('defaults the Kind selection to human', async () => {
  const mocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 1,
    uid: 'uid-1',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  renderDialog();

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Marie' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(mocked).toHaveBeenCalled());
  expect(mocked.mock.calls[0][0].crm.kind).toBe('human');
});

// T52: the simplified add dialog only shows Name + Contact sections
test('Contact section heading is always visible (phones and emails are default-enabled)', () => {
  renderDialog();
  expect(screen.getByText('Contact')).toBeInTheDocument();
});

// The Circles/Tags labels rendered as MUI subtitle2's default <h6>, skipping
// from the dialog's <h2> straight to <h6> (axe heading-order; #2920 review).
test('Circles and Tags are level-3 headings under the dialog title', () => {
  renderDialog();
  expect(screen.getByRole('heading', { level: 3, name: 'Circles' })).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 3, name: 'Tags' })).toBeInTheDocument();
  expect(screen.queryByRole('heading', { level: 6 })).toBeNull();
});

test('Name section heading is always visible', () => {
  renderDialog();
  expect(screen.getByText('Name')).toBeInTheDocument();
});

test('has no structural axe violations and valid ARIA references', async () => {
  renderDialog();
  expectValidAriaReferences(document.body);
  await expectNoA11yViolations();
});

test('submits crm.kind = animal when Animal is selected (T27)', async () => {
  const mocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 3,
    uid: 'uid-3',
    etag: '',
    revision: 1,
    card: {},
    crm: { kind: 'animal' },
  });
  renderDialog();

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Smaug' } });
  fireEvent.mouseDown(screen.getByLabelText('Kind'));
  fireEvent.click(await screen.findByText('Animal'));
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(mocked).toHaveBeenCalled());
  expect(mocked.mock.calls[0][0].crm.kind).toBe('animal');
});

test('submits card.language when set', async () => {
  const mocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 4,
    uid: 'uid-4',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AddContactDialog
          open
          onClose={vi.fn()}
          onContactAdded={vi.fn()}
          availableCircles={[]}
          availableTags={[]}
          enabledFields={resolveEnabledFields(['language'])}
        />
      </SnackbarProvider>
    </DateFormatProvider>,
  );

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Orchestra' } });
  const langInput = screen.getByLabelText('Language');
  fireEvent.change(langInput, { target: { value: 'de' } });
  fireEvent.keyDown(langInput, { key: 'Enter' });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(mocked).toHaveBeenCalled());
  expect(mocked.mock.calls[0][0].card.language).toBe('de');
});

test('defaults the card language to the UI language when not touched', async () => {
  const mocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 6,
    uid: 'uid-6',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  // Set a language explicitly rather than re-deriving the expectation from
  // the same i18n.language expression the component uses.
  await i18n.changeLanguage('fr');
  try {
    render(
      <DateFormatProvider>
        <SnackbarProvider>
          <AddContactDialog
            open
            onClose={vi.fn()}
            onContactAdded={vi.fn()}
            availableCircles={[]}
            availableTags={[]}
            enabledFields={resolveEnabledFields(['language'])}
          />
        </SnackbarProvider>
      </DateFormatProvider>,
    );

    fireEvent.change(screen.getByLabelText(/Prénom/i), { target: { value: 'Ada' } });
    fireEvent.click(screen.getByRole('button', { name: 'Créer' }));

    await waitFor(() => expect(mocked).toHaveBeenCalled());
    expect(mocked.mock.calls[0][0].card.language).toBe('fr');
  } finally {
    await i18n.changeLanguage('en');
  }
});

// #242: the required-field error must reach assistive tech via a live region,
// and the invalid field itself must carry aria-invalid/aria-describedby.
test('an empty first name on submit is announced via role=alert and wires aria-invalid on the field', async () => {
  renderDialog();

  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('First name and last name are required');

  const firstNameField = screen.getByLabelText('First Name *');
  expect(firstNameField).toHaveAttribute('aria-invalid', 'true');
  expect(firstNameField).toHaveAccessibleDescription('First name is required');
});

// The alert's dismiss button must carry a localized accessible name -- MUI
// Alert's default "Close" is hardcoded English regardless of app language,
// so this only fails if closeText is wired to a real translation.
test('the error alert dismiss button is localized, not MUI\'s default English "Close"', async () => {
  await i18n.changeLanguage('de');
  try {
    renderDialog();
    fireEvent.click(screen.getByRole('button', { name: 'Erstellen' }));
    await screen.findByRole('alert');
    expect(screen.getByRole('button', { name: 'Schließen' })).toBeInTheDocument();
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('the first-name error clears once the user starts typing a value', async () => {
  renderDialog();

  fireEvent.click(screen.getByRole('button', { name: 'Create' }));
  await screen.findByRole('alert');
  expect(screen.getByLabelText('First Name *')).toHaveAttribute('aria-invalid', 'true');

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Ada' } });

  expect(screen.getByLabelText('First Name *')).toHaveAttribute('aria-invalid', 'false');
});

// #244: under 1.4.12 text-spacing overrides, the Circles section (the last
// form section before DialogActions) can grow tall enough to collide with
// the Cancel button. The scrollable DialogContent needs enough reserved
// bottom padding to survive that worst case.
test('the dialog content reserves extra bottom padding to survive text-spacing growth', () => {
  renderDialog();

  const content = document.querySelector('.MuiDialogContent-root');
  expect(content).not.toBeNull();
  expect(getComputedStyle(content as Element).paddingBottom).toBe('48px');
});

// T52: submitting with only name submits correctly in the simplified flow
test('submits with just first name', async () => {
  const mocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 7,
    uid: 'uid-7',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  renderDialog();

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Test' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(mocked).toHaveBeenCalled());
  const components = mocked.mock.calls[0]?.[0].card.name?.components;
  expect(
    components?.some(
      (c: { kind: string; value: string }) => c.kind === 'given' && c.value === 'Test',
    ),
  ).toBe(true);
});

// The "Circles" and "Tags" sections share identical field labels ("Select
// existing .../Or create new..."), while the add buttons are now named per
// field (#2911), so every query here is scoped to its own section container.
function circlesSection(): HTMLElement {
  return screen.getByText('Circles').parentElement as HTMLElement;
}
function tagsSection(): HTMLElement {
  return screen.getByText('Tags').parentElement as HTMLElement;
}

test('typing a new circle name and clicking Add shows it as a removable chip', () => {
  renderDialog();
  const section = circlesSection();

  fireEvent.change(within(section).getByLabelText('Or create new...'), {
    target: { value: 'Book Club' },
  });
  fireEvent.click(within(section).getByRole('button', { name: 'Add circle' }));

  expect(within(section).getByText('Book Club')).toBeInTheDocument();

  const chip = within(section).getByText('Book Club').closest('.MuiChip-root') as HTMLElement;
  fireEvent.click(chip.querySelector('svg') as Element);
  expect(within(section).queryByText('Book Club')).not.toBeInTheDocument();
});

test('selecting an existing circle from the dropdown adds it as a chip', () => {
  renderDialog({
    availableCircles: [{ id: 'c1', created_at: '', updated_at: '', name: 'Family' }],
  });
  const section = circlesSection();

  fireEvent.mouseDown(within(section).getByLabelText('Select existing circle...'));
  fireEvent.click(screen.getByRole('option', { name: 'Family' }));

  expect(within(section).getByText('Family')).toBeInTheDocument();
});

test('typing a new tag name and clicking Add shows it as a removable chip', () => {
  renderDialog();
  const section = tagsSection();

  fireEvent.change(within(section).getByLabelText('Or create new...'), {
    target: { value: 'VIP' },
  });
  fireEvent.click(within(section).getByRole('button', { name: 'Add tag' }));

  expect(within(section).getByText('VIP')).toBeInTheDocument();

  const chip = within(section).getByText('VIP').closest('.MuiChip-root') as HTMLElement;
  fireEvent.click(chip.querySelector('svg') as Element);
  expect(within(section).queryByText('VIP')).not.toBeInTheDocument();
});

test('selecting an existing tag from the dropdown adds it as a chip', () => {
  renderDialog({ availableTags: [{ id: 't1', created_at: '', updated_at: '', name: 'Client' }] });
  const section = tagsSection();

  fireEvent.mouseDown(within(section).getByLabelText('Select existing tag...'));
  fireEvent.click(screen.getByRole('option', { name: 'Client' }));

  expect(within(section).getByText('Client')).toBeInTheDocument();
});

// #2911: the four row-add buttons used to be indistinguishable "Add"s.
test('the add-row buttons name their field or item (#2911)', () => {
  renderDialog();
  const addNames = screen
    .getAllByRole('button')
    .map((b) => b.getAttribute('aria-label') ?? (b.textContent ?? '').trim())
    .filter((name) => name === 'Add' || name.startsWith('Add '))
    .sort();
  expect(addNames).toEqual(['Add Email', 'Add Phone', 'Add circle', 'Add tag']);
  expect(addNames).not.toContain('Add');
  expect(new Set(addNames).size).toBe(addNames.length);
});

test('creating a contact with a new circle and an existing tag wires up both memberships', async () => {
  const createMocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 9,
    uid: 'uid-9',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  vi.mocked(createCircle).mockResolvedValue({
    message: 'created',
    circle: { id: 'new-circle-id', created_at: '', updated_at: '', name: 'Book Club' },
  });
  vi.mocked(addCircleMember).mockResolvedValue({
    id: 1,
    circle_id: 'new-circle-id',
    member_vcard_uid: 'uid-9',
  });
  vi.mocked(addContactTag).mockResolvedValue({
    id: 1,
    tag_id: 't1',
    contact_vcard_uid: 'uid-9',
  });

  renderDialog({ availableTags: [{ id: 't1', created_at: '', updated_at: '', name: 'Client' }] });

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Rio' } });
  fireEvent.change(within(circlesSection()).getByLabelText('Or create new...'), {
    target: { value: 'Book Club' },
  });
  fireEvent.click(within(circlesSection()).getByRole('button', { name: 'Add circle' }));
  fireEvent.mouseDown(within(tagsSection()).getByLabelText('Select existing tag...'));
  fireEvent.click(screen.getByRole('option', { name: 'Client' }));
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(createMocked).toHaveBeenCalled());
  await waitFor(() => expect(createCircle).toHaveBeenCalledWith('Book Club'));
  await waitFor(() => expect(addCircleMember).toHaveBeenCalledWith('new-circle-id', 'uid-9'));
  await waitFor(() => expect(addContactTag).toHaveBeenCalledWith('t1', 'uid-9'));
});

test('a failed circle-membership call is swallowed -- the contact was already created', async () => {
  const createMocked = vi.mocked(createContactRecord).mockResolvedValue({
    id: 10,
    uid: 'uid-10',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });
  vi.mocked(createCircle).mockRejectedValue(new UserFacingError('circle create failed'));
  const onContactAdded = vi.fn();

  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AddContactDialog
          open
          onClose={vi.fn()}
          onContactAdded={onContactAdded}
          availableCircles={[]}
          availableTags={[]}
        />
      </SnackbarProvider>
    </DateFormatProvider>,
  );

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Sam' } });
  fireEvent.change(within(circlesSection()).getByLabelText('Or create new...'), {
    target: { value: 'Broken Circle' },
  });
  fireEvent.click(within(circlesSection()).getByRole('button', { name: 'Add circle' }));
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(createMocked).toHaveBeenCalled());
  // Membership failure is silently skipped -- the contact is still reported as added.
  await waitFor(() => expect(onContactAdded).toHaveBeenCalledWith(10));
});

test('shows an error and does not call onContactAdded when contact creation itself fails', async () => {
  vi.mocked(createContactRecord).mockRejectedValue(new UserFacingError('server exploded'));
  const onContactAdded = vi.fn();

  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AddContactDialog
          open
          onClose={vi.fn()}
          onContactAdded={onContactAdded}
          availableCircles={[]}
          availableTags={[]}
        />
      </SnackbarProvider>
    </DateFormatProvider>,
  );

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Fails' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  // May render both as the inline form error and as a snackbar toast.
  await waitFor(() => expect(screen.getAllByText('server exploded').length).toBeGreaterThan(0));
  expect(onContactAdded).not.toHaveBeenCalled();
});

test('a server VALIDATION_ERROR on card.name lands on the first-name field, keeps the draft, and clears on edit (issue #1478)', async () => {
  vi.mocked(createContactRecord).mockRejectedValue(
    new ApiError('Request validation failed', 'VALIDATION_ERROR', 400, {
      'card.name': 'Name is not acceptable',
    }),
  );
  const onContactAdded = vi.fn();

  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AddContactDialog
          open
          onClose={vi.fn()}
          onContactAdded={onContactAdded}
          availableCircles={[]}
          availableTags={[]}
        />
      </SnackbarProvider>
    </DateFormatProvider>,
  );

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Rejected' } });
  fireEvent.change(screen.getByLabelText('Last Name'), { target: { value: 'ByServer' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  const field = screen.getByLabelText('First Name *');
  await waitFor(() => expect(field).toHaveAttribute('aria-invalid', 'true'));
  // The message is the field's helper text, and the dialog's banner is not
  // used for it (the snackbar toast is the only other place it may appear).
  expect(screen.getByText('Name is not acceptable', { selector: 'p' })).toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  expect(field).toHaveValue('Rejected');
  expect(screen.getByLabelText('Last Name')).toHaveValue('ByServer');
  expect(onContactAdded).not.toHaveBeenCalled();

  fireEvent.change(field, { target: { value: 'Rejected again' } });
  expect(field).not.toHaveAttribute('aria-invalid', 'true');
});

// Issue #1780: opening the dialog should put the caret in the first field, so
// a new contact can be typed immediately.
test('focuses the First Name field on open', () => {
  renderDialog();
  expect(screen.getByLabelText('First Name *')).toHaveFocus();
});

// Issue #1781: below the `sm` breakpoint the long create-contact form takes the
// whole screen instead of staying a cramped centred modal.
test('renders full-screen below the sm breakpoint', () => {
  const originalMatchMedia = window.matchMedia;
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: query.includes('max-width:599.95px'),
    media: query,
    onchange: null,
    addListener: vi.fn(),
    removeListener: vi.fn(),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    dispatchEvent: vi.fn(),
  }));

  try {
    renderDialog();
    expect(document.querySelector('.MuiDialog-paperFullScreen')).not.toBeNull();
  } finally {
    window.matchMedia = originalMatchMedia;
  }
});

test('stays a centred dialog at sm and above', () => {
  const originalMatchMedia = window.matchMedia;
  window.matchMedia = vi.fn().mockImplementation((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: vi.fn(),
    removeListener: vi.fn(),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    dispatchEvent: vi.fn(),
  }));

  try {
    renderDialog();
    expect(document.querySelector('.MuiDialog-paperFullScreen')).toBeNull();
  } finally {
    window.matchMedia = originalMatchMedia;
  }
});

// Issue #1780: every editable field/shortcut arms the discard guard -- not
// just the first-name input the parameterised guard suite types into.
test('phone, email, and Enter-to-add circle/tag edits all arm the discard guard', () => {
  renderDialog();

  // Add a phone row and an email row, then type into them.
  fireEvent.click(screen.getByRole('button', { name: 'Add Phone' }));
  fireEvent.click(screen.getByRole('button', { name: 'Add Email' }));
  fireEvent.change(screen.getByLabelText('Phone'), { target: { value: '555-0100' } });
  fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'ada@example.com' } });

  // Enter in either "Or create new..." field adds the chip.
  const newFields = screen.getAllByLabelText('Or create new...');
  fireEvent.change(newFields[0], { target: { value: 'Book Club' } });
  fireEvent.keyDown(newFields[0], { key: 'Enter' });
  fireEvent.change(newFields[1], { target: { value: 'VIP' } });
  fireEvent.keyDown(newFields[1], { key: 'Enter' });

  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
});

// Issue #1780 regression: the form is dirty with the first name that was just
// submitted, and the parent navigates to the new contact. The discard guard
// must not intercept that navigation -- otherwise the contact is created but
// the user is left on /contacts with a "Discard unsaved changes?" dialog.
test('navigates to the created contact even though the form was dirty', async () => {
  vi.mocked(createContactRecord).mockResolvedValue({
    id: 42,
    uid: 'uid-42',
    etag: '',
    revision: 1,
    card: {},
    crm: {},
  });

  function AddContactRoute() {
    const navigate = useNavigate();
    return (
      <AddContactDialog
        open
        onClose={vi.fn()}
        onContactAdded={(contactId) => void navigate(`/contacts/${contactId}`)}
        availableCircles={[]}
        availableTags={[]}
      />
    );
  }

  const router = createMemoryRouter(
    [
      { path: '/contacts', element: <AddContactRoute /> },
      { path: '/contacts/:id', element: <div>contact detail</div> },
    ],
    { initialEntries: ['/contacts'] },
  );

  render(
    <DateFormatProvider>
      <SnackbarProvider>
        <RouterProvider router={router} />
      </SnackbarProvider>
    </DateFormatProvider>,
  );

  fireEvent.change(screen.getByLabelText('First Name *'), { target: { value: 'Grace' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create' }));

  await waitFor(() => expect(router.state.location.pathname).toBe('/contacts/42'));
  expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument();
});
