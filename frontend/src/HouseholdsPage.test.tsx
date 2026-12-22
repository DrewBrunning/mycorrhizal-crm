import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { ApiError } from './api/client';
import type { Contact, ContactsResponse } from './api/contacts';
import { getContacts, getContactsByUid } from './api/contacts';
import { suggestContactAddresses } from './api/dataSuggestions';
import {
  acceptAddressHouseholdSuggestion,
  applyHouseholdAddress,
  createHousehold,
  deleteHousehold,
  dismissAddressHouseholdSuggestion,
  type Household,
  type HouseholdListResponse,
  type HouseholdMember,
  listHouseholds,
  removeHouseholdMember,
  suggestAddressHouseholds,
  suggestHouseholdRelationships,
  updateHousehold,
  updateHouseholdMember,
} from './api/households';
import { SnackbarProvider } from './context/SnackbarContext';
import HouseholdsPage from './HouseholdsPage';
import { expectNoA11yViolations } from './testSupport/axe';
import { UserFacingError } from './utils/userFacingError';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

vi.mock('./api/households', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/households')>();
  return {
    ...actual,
    listHouseholds: vi.fn(),
    createHousehold: vi.fn(),
    updateHousehold: vi.fn(),
    deleteHousehold: vi.fn(),
    addHouseholdMember: vi.fn(),
    removeHouseholdMember: vi.fn(),
    updateHouseholdMember: vi.fn(),
    suggestHouseholdRelationships: vi.fn(),
    suggestAddressHouseholds: vi.fn(),
    acceptAddressHouseholdSuggestion: vi.fn(),
    dismissAddressHouseholdSuggestion: vi.fn(),
    applyHouseholdAddress: vi.fn(),
  };
});

vi.mock('./api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contacts')>();
  return {
    ...actual,
    getContactsByUid: vi.fn(),
    getContacts: vi.fn(),
  };
});

vi.mock('./api/dataSuggestions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/dataSuggestions')>();
  return {
    ...actual,
    suggestContactAddresses: vi.fn(),
  };
});

const listHouseholdsMock = vi.mocked(listHouseholds);
const createHouseholdMock = vi.mocked(createHousehold);
const updateHouseholdMock = vi.mocked(updateHousehold);
const deleteHouseholdMock = vi.mocked(deleteHousehold);
const removeHouseholdMemberMock = vi.mocked(removeHouseholdMember);
const updateHouseholdMemberMock = vi.mocked(updateHouseholdMember);
const suggestHouseholdRelationshipsMock = vi.mocked(suggestHouseholdRelationships);
const suggestAddressHouseholdsMock = vi.mocked(suggestAddressHouseholds);
const acceptAddressHouseholdSuggestionMock = vi.mocked(acceptAddressHouseholdSuggestion);
const dismissAddressHouseholdSuggestionMock = vi.mocked(dismissAddressHouseholdSuggestion);
const applyHouseholdAddressMock = vi.mocked(applyHouseholdAddress);
const getContactsByUidMock = vi.mocked(getContactsByUid);
const getContactsMock = vi.mocked(getContacts);
const suggestContactAddressesMock = vi.mocked(suggestContactAddresses);

function household(overrides: Partial<Household> = {}): Household {
  return {
    id: 'h1',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'Smith Family',
    type: 'family_unit',
    ...overrides,
  };
}

function member(overrides: Partial<HouseholdMember> = {}): HouseholdMember {
  return {
    id: 1,
    household_id: 'h1',
    member_vcard_uid: 'alice-uid',
    role: 'adult',
    ...overrides,
  };
}

function listResponse(overrides: Partial<HouseholdListResponse> = {}): HouseholdListResponse {
  return {
    households: [household()],
    total: 1,
    next_cursor: '',
    limit: 200,
    members: [member()],
    ...overrides,
  };
}

function contact(overrides: Partial<Contact> = {}): Contact {
  return { ID: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Anderson', ...overrides };
}

beforeEach(() => {
  getContactsByUidMock.mockResolvedValue(new Map([['alice-uid', contact()]]));
  suggestContactAddressesMock.mockResolvedValue({ suggestions: [], total: 0 });
  getContactsMock.mockResolvedValue({
    contacts: [],
    next_cursor: '',
    limit: 40,
  } as ContactsResponse);
});

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname + location.search}</div>;
}

function renderPage(initialEntry = '/households') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <SnackbarProvider>
        <HouseholdsPage />
        <LocationProbe />
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

test('loads and renders the household list with resolved member names', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());

  renderPage();

  expect(await screen.findByText('Smith Family')).toBeInTheDocument();
  expect(screen.getByText('Alice Anderson')).toBeInTheDocument();
  expect(listHouseholdsMock).toHaveBeenCalledWith({ limit: 200, include_members: true });
});

test('renders the empty state when there are no households', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse({ households: [], members: [] }));

  renderPage();

  expect(
    await screen.findByText(
      'No households yet. Create one for the people who share a home to get shared-address suggestions and a combined card and gift list.',
    ),
  ).toBeInTheDocument();
});

test('explains what households do and how they differ from circles', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());

  renderPage();

  expect(
    await screen.findByText(
      'Households group the people and pets who share a home. They power shared-address suggestions and a combined card and gift list, and their members count as ambient contacts for cadence. Unlike a circle, a household is about living together, not a social group.',
    ),
  ).toBeInTheDocument();
});

test('a fetch failure surfaces an error alert', async () => {
  listHouseholdsMock.mockRejectedValue(new UserFacingError('network down'));

  renderPage();

  expect(await screen.findByText('network down')).toBeInTheDocument();
});

test('creating a household calls createHousehold with the entered name and type, then shows success', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse({ households: [], members: [] }));
  createHouseholdMock.mockResolvedValue(household({ id: 'h2', name: 'New Household' }));

  renderPage();
  await screen.findByText(/No households yet/);

  fireEvent.click(screen.getByRole('button', { name: 'Add Household' }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Household' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(createHouseholdMock).toHaveBeenCalledWith({
      name: 'New Household',
      type: 'family_unit',
    });
  });
  expect(await screen.findByText('Household created')).toBeInTheDocument();
});

test('a successful create that finds address suggestions nudges the user to review them', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse({ households: [], members: [] }));
  createHouseholdMock.mockResolvedValue(household({ id: 'h2', name: 'New Household' }));
  suggestContactAddressesMock.mockResolvedValue({
    suggestions: [
      {
        contact_vcard_uid: 'alice-uid',
        contact_name: 'Alice Anderson',
        source_kind: 'household',
        source_id: 'h1',
        source_name: 'Smith Family',
        address_key: 'addr-key-1',
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });

  renderPage();
  await screen.findByText(/No households yet/);

  fireEvent.click(screen.getByRole('button', { name: 'Add Household' }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Household' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(
    await screen.findByText(
      'New address suggestions are available — review them under Settings → Data.',
    ),
  ).toBeInTheDocument();
});

test('a failing best-effort address-suggestion nudge after create does not break the create flow', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse({ households: [], members: [] }));
  createHouseholdMock.mockResolvedValue(household({ id: 'h2', name: 'New Household' }));
  suggestContactAddressesMock.mockRejectedValue(new UserFacingError('scan boom'));

  renderPage();
  await screen.findByText(/No households yet/);

  fireEvent.click(screen.getByRole('button', { name: 'Add Household' }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'New Household' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  // The create itself still succeeds and reports success even though the
  // nudge fetch failed -- it's explicitly best-effort.
  expect(await screen.findByText('Household created')).toBeInTheDocument();
});

test('editing a household pre-fills the dialog and calls updateHousehold with the id', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  updateHouseholdMock.mockResolvedValue(household({ name: 'Smith Family Renamed' }));

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  const nameInput = screen.getByLabelText('Name *') as HTMLInputElement;
  expect(nameInput.value).toBe('Smith Family');

  fireEvent.change(nameInput, { target: { value: 'Smith Family Renamed' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(updateHouseholdMock).toHaveBeenCalledWith('h1', {
      name: 'Smith Family Renamed',
      type: 'family_unit',
    });
  });
  expect(await screen.findByText('Household updated')).toBeInTheDocument();
});

test('deleting a household prompts for confirmation and calls deleteHousehold when confirmed', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  listHouseholdsMock.mockResolvedValue(listResponse());
  deleteHouseholdMock.mockResolvedValue(undefined);

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(confirmSpy).toHaveBeenCalledWith(
    'Are you sure you want to delete this household? Its members will not be deleted.',
  );
  await waitFor(() => expect(deleteHouseholdMock).toHaveBeenCalledWith('h1'));
  expect(await screen.findByText('Household deleted')).toBeInTheDocument();

  confirmSpy.mockRestore();
});

test('declining the delete confirmation never calls deleteHousehold', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listHouseholdsMock.mockResolvedValue(listResponse());

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  expect(confirmSpy).toHaveBeenCalled();
  expect(deleteHouseholdMock).not.toHaveBeenCalled();

  confirmSpy.mockRestore();
});

test('a failed delete is swallowed by the page (error already surfaced by the hook)', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  listHouseholdsMock.mockResolvedValue(listResponse());
  deleteHouseholdMock.mockRejectedValue(new UserFacingError('delete boom'));

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() => expect(deleteHouseholdMock).toHaveBeenCalled());
  // No "Household deleted" success toast, and no unhandled rejection crash.
  expect(screen.queryByText('Household deleted')).toBeNull();

  confirmSpy.mockRestore();
});

test('suggesting relationships reports the number of newly generated suggestions', async () => {
  listHouseholdsMock.mockResolvedValue(
    listResponse({ members: [member(), member({ id: 2, member_vcard_uid: 'bob-uid' })] }),
  );
  suggestHouseholdRelationshipsMock.mockResolvedValue({
    message: 'ok',
    household_id: 'h1',
    suggested_edges: [],
    total: 3,
  });

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest relationships' }));

  await waitFor(() => expect(suggestHouseholdRelationshipsMock).toHaveBeenCalledWith('h1'));
  expect(
    await screen.findByText(
      "Generated 3 new suggested relationships. Review them on the members' contact pages.",
    ),
  ).toBeInTheDocument();
});

test('suggesting relationships with no new results shows the "no new suggestions" info message', async () => {
  listHouseholdsMock.mockResolvedValue(
    listResponse({ members: [member(), member({ id: 2, member_vcard_uid: 'bob-uid' })] }),
  );
  suggestHouseholdRelationshipsMock.mockResolvedValue({
    message: 'ok',
    household_id: 'h1',
    suggested_edges: [],
    total: 0,
  });

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest relationships' }));

  expect(
    await screen.findByText(
      'No new suggestions — the existing relationships already cover this household.',
    ),
  ).toBeInTheDocument();
});

test('a suggest-relationships failure is swallowed without crashing the page', async () => {
  listHouseholdsMock.mockResolvedValue(
    listResponse({ members: [member(), member({ id: 2, member_vcard_uid: 'bob-uid' })] }),
  );
  suggestHouseholdRelationshipsMock.mockRejectedValue(new UserFacingError('suggest boom'));

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest relationships' }));

  await waitFor(() => expect(suggestHouseholdRelationshipsMock).toHaveBeenCalled());
  expect(screen.queryByText(/Generated \d+ new/)).toBeNull();
});

test('changing a member role calls updateHouseholdMember with the new role', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  updateHouseholdMemberMock.mockResolvedValue(undefined);

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.mouseDown(screen.getByLabelText('Role'));
  fireEvent.click(await screen.findByRole('option', { name: 'Child' }));

  await waitFor(() => {
    expect(updateHouseholdMemberMock).toHaveBeenCalledWith('h1', 'alice-uid', 'child');
  });
});

test('a failed role change triggers a refresh so the select reverts to the server state', async () => {
  listHouseholdsMock.mockResolvedValueOnce(listResponse());
  updateHouseholdMemberMock.mockRejectedValue(new UserFacingError('role change boom'));
  listHouseholdsMock.mockResolvedValueOnce(listResponse());

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.mouseDown(screen.getByLabelText('Role'));
  fireEvent.click(await screen.findByRole('option', { name: 'Child' }));

  await waitFor(() => expect(listHouseholdsMock).toHaveBeenCalledTimes(2));
});

test('removing a member calls removeHouseholdMember with the household id and member uid', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  removeHouseholdMemberMock.mockResolvedValue(undefined);

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByLabelText(/^Remove .* from household$/));

  await waitFor(() => {
    expect(removeHouseholdMemberMock).toHaveBeenCalledWith('h1', 'alice-uid');
  });
});

test('a failed member removal does not crash the page', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  removeHouseholdMemberMock.mockRejectedValue(new UserFacingError('remove boom'));

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByLabelText(/^Remove .* from household$/));

  await waitFor(() => expect(removeHouseholdMemberMock).toHaveBeenCalled());
  expect(screen.getByText('Smith Family')).toBeInTheDocument();
});

test('adding a member via the contact search calls addHouseholdMember with the selected contact', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  getContactsMock.mockResolvedValue({
    contacts: [{ ID: 2, uid: 'carol-uid', firstname: 'Carol', lastname: 'Clark' }],
    next_cursor: '',
    limit: 40,
  } as ContactsResponse);
  const { addHouseholdMember } = await import('./api/households');
  vi.mocked(addHouseholdMember).mockResolvedValue({
    id: 9,
    household_id: 'h1',
    member_vcard_uid: 'carol-uid',
  });

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Add Member' }));
  const searchBox = screen.getByPlaceholderText('Search contacts…');
  fireEvent.change(searchBox, { target: { value: 'carol' } });

  const option = await screen.findByRole('option', { name: 'Carol Clark' });
  fireEvent.click(option);

  await waitFor(() => {
    expect(vi.mocked(addHouseholdMember)).toHaveBeenCalledWith('h1', {
      member_vcard_uid: 'carol-uid',
      role: 'adult',
    });
  });
});

test('scanning for address suggestions renders the returned suggestions', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockResolvedValue({
    suggestions: [
      {
        address_hash: 'addr-1',
        member_hash: 'mem-1',
        member_vcard_uids: ['alice-uid'],
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));

  expect(await screen.findByText('123 Main St')).toBeInTheDocument();
  expect(screen.getByText('Shared-address suggestions')).toBeInTheDocument();
});

test('a null suggestions payload from the backend normalizes to the empty state instead of crashing', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  // T64: a nil Go slice marshals as `null`; the TS type promises an array.
  suggestAddressHouseholdsMock.mockResolvedValue({
    suggestions: null as unknown as [],
    total: 0,
  });

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));

  expect(
    await screen.findByText(
      'No shared-address suggestions found. Add addresses to more contacts to find groups here.',
    ),
  ).toBeInTheDocument();
});

test('a scan failure surfaces the scanFailed error message', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockRejectedValue(new UserFacingError('scan endpoint down'));

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));

  expect(await screen.findByText("Couldn't scan shared addresses")).toBeInTheDocument();
});

test('accepting an address suggestion calls acceptAddressHouseholdSuggestion, removes it, and refreshes', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockResolvedValue({
    suggestions: [
      {
        address_hash: 'addr-1',
        member_hash: 'mem-1',
        member_vcard_uids: ['alice-uid'],
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });
  acceptAddressHouseholdSuggestionMock.mockResolvedValue(household({ id: 'h9' }));

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));
  await screen.findByText('123 Main St');

  fireEvent.click(screen.getByRole('button', { name: /^Accept\b/ }));

  await waitFor(() => {
    expect(acceptAddressHouseholdSuggestionMock).toHaveBeenCalledWith(['alice-uid']);
  });
  expect(await screen.findByText('Household created from the suggestion')).toBeInTheDocument();
  // The accepted card is removed from the list.
  expect(screen.queryByText('123 Main St')).toBeNull();
});

test('a failed accept re-scans instead of leaving a stale suggestion displayed', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockResolvedValueOnce({
    suggestions: [
      {
        address_hash: 'addr-1',
        member_hash: 'mem-1',
        member_vcard_uids: ['alice-uid'],
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });
  acceptAddressHouseholdSuggestionMock.mockRejectedValue(new UserFacingError('accept boom'));
  suggestAddressHouseholdsMock.mockResolvedValueOnce({ suggestions: [], total: 0 });

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));
  await screen.findByText('123 Main St');

  fireEvent.click(screen.getByRole('button', { name: /^Accept\b/ }));

  await waitFor(() => expect(suggestAddressHouseholdsMock).toHaveBeenCalledTimes(2));
  expect(
    await screen.findByText(
      'No shared-address suggestions found. Add addresses to more contacts to find groups here.',
    ),
  ).toBeInTheDocument();
});

test('dismissing an address suggestion calls dismissAddressHouseholdSuggestion and removes it', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockResolvedValue({
    suggestions: [
      {
        address_hash: 'addr-1',
        member_hash: 'mem-1',
        member_vcard_uids: ['alice-uid'],
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });
  dismissAddressHouseholdSuggestionMock.mockResolvedValue(undefined);

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));
  await screen.findByText('123 Main St');

  fireEvent.click(screen.getByRole('button', { name: /^Dismiss\b/ }));

  await waitFor(() => {
    expect(dismissAddressHouseholdSuggestionMock).toHaveBeenCalledWith(['alice-uid']);
  });
  expect(await screen.findByText('Suggestion dismissed')).toBeInTheDocument();
  expect(screen.queryByText('123 Main St')).toBeNull();
});

test('a failed dismiss surfaces the fetch error but leaves the page usable', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  suggestAddressHouseholdsMock.mockResolvedValue({
    suggestions: [
      {
        address_hash: 'addr-1',
        member_hash: 'mem-1',
        member_vcard_uids: ['alice-uid'],
        address: { full: '123 Main St' },
      },
    ],
    total: 1,
  });
  dismissAddressHouseholdSuggestionMock.mockRejectedValue(new UserFacingError('dismiss boom'));

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Suggest Households' }));
  await screen.findByText('123 Main St');

  fireEvent.click(screen.getByRole('button', { name: /^Dismiss\b/ }));

  await waitFor(() => expect(dismissAddressHouseholdSuggestionMock).toHaveBeenCalled());
  // The card stays -- dismiss failed, so it wasn't filtered out.
  expect(screen.getByText('123 Main St')).toBeInTheDocument();
});

test('a member-resolution failure falls back to an empty contact map instead of crashing', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  getContactsByUidMock.mockRejectedValue(new UserFacingError('resolve boom'));

  renderPage();

  // Falls back to displaying the raw vcard uid when names can't be resolved.
  expect(await screen.findByText('alice-uid')).toBeInTheDocument();
});

// #3845: Circles, Tags and Households share one Groups switcher. Households is
// current on its own route; the other two link to /circles and /circles?tab=tags.
test('the page-header group switcher links Circles, Tags and Households with Households current', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  renderPage();
  await screen.findByText('Smith Family');

  const header = screen.getByTestId('page-header');
  const group = within(header).getByRole('group', { name: 'Group views' });
  const circles = within(group).getByRole('link', { name: 'Circles' });
  const tags = within(group).getByRole('link', { name: 'Tags' });
  const households = within(group).getByRole('link', { name: 'Households' });
  expect(circles).toHaveAttribute('href', '/circles');
  expect(circles).not.toHaveAttribute('aria-current');
  expect(tags).toHaveAttribute('href', '/circles?tab=tags');
  expect(tags).not.toHaveAttribute('aria-current');
  expect(households).toHaveAttribute('href', '/households');
  expect(households).toHaveAttribute('aria-current', 'page');
  for (const link of [circles, tags, households]) {
    expect(link).not.toHaveAttribute('aria-pressed');
  }

  await expectNoA11yViolations();
});

test('choosing Tags from Households navigates to /circles?tab=tags', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('link', { name: 'Tags' }));
  await waitFor(() =>
    expect(screen.getByTestId('location')).toHaveTextContent('/circles?tab=tags'),
  );
});

test('choosing Circles from Households navigates to /circles', async () => {
  listHouseholdsMock.mockResolvedValue(listResponse());
  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('link', { name: 'Circles' }));
  await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/circles'));
});

// #3852: apply the household's address to its members through an explicit,
// previewed dialog.
const householdAddress = {
  components: [
    { kind: 'name', value: '1 Main St' },
    { kind: 'locality', value: 'Springfield' },
    { kind: 'region', value: 'IL' },
    { kind: 'postcode', value: '62704' },
  ],
};

function twoMemberListResponse(overrides: Partial<HouseholdListResponse> = {}) {
  return listResponse({
    households: [household({ address: householdAddress })],
    members: [member(), member({ id: 2, member_vcard_uid: 'bob-uid', role: 'child' })],
    ...overrides,
  });
}

function resolvedApplyResponse(
  dryRun: boolean,
  members: Array<{
    member_vcard_uid: string;
    outcome:
      | 'added'
      | 'replaced'
      | 'unchanged'
      | 'skipped_has_home'
      | 'skipped_stale'
      | 'skipped_not_current'
      | 'skipped_pet'
      | 'failed';
    revision?: string;
    previous_address?: { components?: Array<{ kind: string; value: string }>; full?: string };
    reason_code?: string;
  }>,
  sensitiveTriggered = false,
) {
  return {
    dry_run: dryRun,
    mode: 'fill_empty' as const,
    sensitive_source: {
      triggered: sensitiveTriggered,
      member_vcard_uids: sensitiveTriggered ? ['alice-uid'] : [],
    },
    members: members.map((m) => ({ revision: 'rev-1', ...m })),
  };
}

beforeEach(() => {
  getContactsByUidMock.mockResolvedValue(
    new Map([
      ['alice-uid', contact()],
      ['bob-uid', contact({ ID: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' })],
    ]),
  );
});

test('shows Apply address to members only on households that have an address', async () => {
  listHouseholdsMock.mockResolvedValue(
    listResponse({
      households: [
        household({ id: 'h1', name: 'With Address', address: householdAddress }),
        household({ id: 'h2', name: 'No Address' }),
      ],
      members: [member()],
    }),
  );

  renderPage();
  await screen.findByText('With Address');

  const buttons = screen.getAllByRole('button', { name: 'Apply address to members' });
  expect(buttons).toHaveLength(1);
  const withAddressCard = buttons[0].closest('.MuiPaper-root');
  expect(withAddressCard).toHaveTextContent('With Address');
});

test('previews two members with Will add, then applies and shows Added with no further action', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(true, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        { member_vcard_uid: 'bob-uid', outcome: 'added' },
      ]),
    )
    .mockResolvedValueOnce(
      resolvedApplyResponse(false, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        { member_vcard_uid: 'bob-uid', outcome: 'added' },
      ]),
    );

  renderPage();
  await screen.findByText('Smith Family');

  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });

  await waitFor(() =>
    expect(applyHouseholdAddressMock).toHaveBeenCalledWith('h1', {
      mode: 'fill_empty',
      dry_run: true,
    }),
  );
  expect(within(dialog).getByText('Alice Anderson')).toBeInTheDocument();
  expect(within(dialog).getByText('Bob Brown')).toBeInTheDocument();
  expect(within(dialog).getAllByText('Will add')).toHaveLength(2);
  const applyButton = within(dialog).getByRole('button', { name: 'Apply' });
  expect(applyButton).toBeEnabled();

  fireEvent.click(applyButton);

  await waitFor(() =>
    expect(applyHouseholdAddressMock).toHaveBeenLastCalledWith('h1', {
      mode: 'fill_empty',
      dry_run: false,
      member_revisions: { 'alice-uid': 'rev-1', 'bob-uid': 'rev-1' },
    }),
  );
  expect(await within(dialog).findAllByText('Added')).toHaveLength(2);
  expect(within(dialog).queryByRole('button', { name: 'Apply' })).toBeNull();
  expect(within(dialog).getByRole('button', { name: 'Close' })).toBeInTheDocument();
  await waitFor(() => expect(getContactsByUidMock.mock.calls.length).toBeGreaterThanOrEqual(2));
});

test('fill-empty skips a member with another home address; replace shows Will replace and the old address', async () => {
  listHouseholdsMock.mockResolvedValue(
    listResponse({
      households: [household({ address: householdAddress })],
      members: [member()],
    }),
  );
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(true, [{ member_vcard_uid: 'alice-uid', outcome: 'skipped_has_home' }]),
    )
    .mockResolvedValueOnce({
      ...resolvedApplyResponse(true, [
        {
          member_vcard_uid: 'alice-uid',
          outcome: 'replaced',
          previous_address: {
            components: [
              { kind: 'name', value: '77 Other Rd' },
              { kind: 'locality', value: 'Shelbyville' },
            ],
          },
        },
      ]),
      mode: 'replace_home' as const,
    });

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });

  expect(await within(dialog).findByText('Has a home address (skipped)')).toBeInTheDocument();
  expect(within(dialog).getByRole('button', { name: 'Apply' })).toBeDisabled();

  fireEvent.click(within(dialog).getByRole('radio', { name: 'Replace home addresses' }));

  await waitFor(() =>
    expect(applyHouseholdAddressMock).toHaveBeenLastCalledWith('h1', {
      mode: 'replace_home',
      dry_run: true,
    }),
  );
  expect(await within(dialog).findByText('Will replace')).toBeInTheDocument();
  expect(
    within(dialog).getByText('Previous address: 77 Other Rd, Shelbyville'),
  ).toBeInTheDocument();
  expect(within(dialog).getByRole('button', { name: 'Apply' })).toBeEnabled();
});

test('a sensitive source requires the acknowledgement checkbox before Apply is enabled', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(
        true,
        [
          { member_vcard_uid: 'alice-uid', outcome: 'added' },
          { member_vcard_uid: 'bob-uid', outcome: 'added' },
        ],
        true,
      ),
    )
    .mockResolvedValueOnce(
      resolvedApplyResponse(
        false,
        [
          { member_vcard_uid: 'alice-uid', outcome: 'added' },
          { member_vcard_uid: 'bob-uid', outcome: 'added' },
        ],
        true,
      ),
    );

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });

  expect(
    await within(dialog).findByText(
      'This address matches a private or secret address on: Alice Anderson',
    ),
  ).toBeInTheDocument();
  const checkbox = within(dialog).getByRole('checkbox', {
    name: 'I understand this address may come from a private or secret contact',
  });
  expect(checkbox).toBeRequired();
  const applyButton = within(dialog).getByRole('button', { name: 'Apply' });
  expect(applyButton).toBeDisabled();

  fireEvent.click(checkbox);
  expect(applyButton).toBeEnabled();
  await expectNoA11yViolations();

  fireEvent.click(applyButton);

  await waitFor(() =>
    expect(applyHouseholdAddressMock).toHaveBeenLastCalledWith('h1', {
      mode: 'fill_empty',
      dry_run: false,
      acknowledge_sensitive: true,
      member_revisions: { 'alice-uid': 'rev-1', 'bob-uid': 'rev-1' },
    }),
  );
});

test('the final view reports a stale member as skipped while others are applied', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(true, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        { member_vcard_uid: 'bob-uid', outcome: 'added' },
      ]),
    )
    .mockResolvedValueOnce(
      resolvedApplyResponse(false, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        { member_vcard_uid: 'bob-uid', outcome: 'skipped_stale' },
      ]),
    );

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });
  await within(dialog).findAllByText('Will add');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Apply' }));

  expect(await within(dialog).findByText('Added')).toBeInTheDocument();
  expect(within(dialog).getByText('Contact changed (skipped)')).toBeInTheDocument();
  expect(within(dialog).queryByRole('button', { name: 'Apply' })).toBeNull();
});

test('a failed apply surfaces a translated reason code inside the dialog', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(true, [{ member_vcard_uid: 'alice-uid', outcome: 'added' }]),
    )
    .mockRejectedValueOnce(
      new ApiError('server text', 'CONFLICT', 409, undefined, 'req-1', 'household_address_missing'),
    );

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });
  await within(dialog).findByText('Will add');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Apply' }));

  expect(await within(dialog).findByRole('alert')).toHaveTextContent(
    'The household has no address to apply',
  );
  expect(applyHouseholdAddressMock).toHaveBeenCalledTimes(2);
  expect(within(dialog).getByRole('button', { name: 'Apply' })).toBeEnabled();
});

test('a preview failure surfaces the missing-address reason code', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock.mockRejectedValueOnce(
    new ApiError(
      'The household has no address to apply',
      'CONFLICT',
      409,
      undefined,
      'req-2',
      'household_address_missing',
    ),
  );

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));

  expect(await screen.findByText('The household has no address to apply')).toBeInTheDocument();
});

test('a final failed member shows Failed with its translated reason code', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock
    .mockResolvedValueOnce(
      resolvedApplyResponse(true, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        { member_vcard_uid: 'bob-uid', outcome: 'added' },
      ]),
    )
    .mockResolvedValueOnce(
      resolvedApplyResponse(false, [
        { member_vcard_uid: 'alice-uid', outcome: 'added' },
        {
          member_vcard_uid: 'bob-uid',
          outcome: 'failed',
          reason_code: 'household_address_missing',
        },
      ]),
    );

  renderPage();
  await screen.findByText('Smith Family');
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });
  await within(dialog).findAllByText('Will add');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Apply' }));

  expect(await within(dialog).findByText('Failed')).toBeInTheDocument();
  expect(within(dialog).getByText('The household has no address to apply')).toBeInTheDocument();
});

test('closing the dialog returns focus to the opener', async () => {
  listHouseholdsMock.mockResolvedValue(twoMemberListResponse());
  applyHouseholdAddressMock.mockResolvedValue(
    resolvedApplyResponse(true, [
      { member_vcard_uid: 'alice-uid', outcome: 'added' },
      { member_vcard_uid: 'bob-uid', outcome: 'added' },
    ]),
  );

  renderPage();
  await screen.findByText('Smith Family');
  const opener = screen.getByRole('button', { name: 'Apply address to members' });
  opener.focus();
  fireEvent.click(opener);
  const dialog = await screen.findByRole('dialog', { name: 'Apply address to members' });
  await within(dialog).findAllByText('Will add');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));

  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  await waitFor(() => expect(document.activeElement).toBe(opener));
});
