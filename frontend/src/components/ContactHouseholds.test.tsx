import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import * as contactsApi from '../api/contacts';
import * as householdsApi from '../api/households';
import ContactHouseholds from './ContactHouseholds';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const household: householdsApi.Household = {
  id: 'h1',
  created_at: '',
  updated_at: '',
  name: 'Smith Family',
  type: 'family_unit',
  address: {
    components: [
      { kind: 'name', value: '1 Main St' },
      { kind: 'locality', value: 'Springfield' },
    ],
  },
};

beforeEach(() => {
  vi.spyOn(contactsApi, 'getContactsByUid').mockResolvedValue(
    new Map([['bob-uid', { ID: 2, uid: 'bob-uid', firstname: 'Bob', lastname: 'Brown' }]]) as Map<
      string,
      contactsApi.Contact
    >,
  );
});

function renderBlock() {
  return render(
    <MemoryRouter>
      <ContactHouseholds contactUid="alice-uid" />
    </MemoryRouter>,
  );
}

test('shows household name, address, own role and co-member links for a member', async () => {
  const spy = vi.spyOn(householdsApi, 'listHouseholds').mockResolvedValue({
    households: [household],
    total: 1,
    next_cursor: '',
    limit: 100,
    members: [
      { id: 1, household_id: 'h1', member_vcard_uid: 'alice-uid', role: 'adult' },
      { id: 2, household_id: 'h1', member_vcard_uid: 'bob-uid', role: 'child' },
    ],
  });
  renderBlock();

  expect(await screen.findByRole('link', { name: 'Smith Family' })).toHaveAttribute(
    'href',
    '/households',
  );
  expect(screen.getByText('1 Main St, Springfield')).toBeInTheDocument();
  expect(screen.getByText(/Adult/)).toBeInTheDocument();
  expect(await screen.findByRole('link', { name: 'Bob Brown' })).toHaveAttribute(
    'href',
    '/contacts/2',
  );
  expect(spy).toHaveBeenCalledWith(
    expect.objectContaining({ member_vcard_uid: 'alice-uid', include_members: true }),
  );
});

test('renders nothing for a contact in no household', async () => {
  vi.spyOn(householdsApi, 'listHouseholds').mockResolvedValue({
    households: [],
    total: 0,
    next_cursor: '',
    limit: 100,
    members: [],
  });
  const { container } = renderBlock();
  await vi.waitFor(() => expect(householdsApi.listHouseholds).toHaveBeenCalled());
  expect(container).toBeEmptyDOMElement();
});

test('renders nothing when the lookup fails', async () => {
  vi.spyOn(householdsApi, 'listHouseholds').mockRejectedValue(new Error('boom'));
  const { container } = renderBlock();
  await vi.waitFor(() => expect(householdsApi.listHouseholds).toHaveBeenCalled());
  expect(container).toBeEmptyDOMElement();
});

// Issue #4607: households past the first page are listed, with their members.
test('lists households and co-members from later pages', async () => {
  const spy = vi
    .spyOn(householdsApi, 'listHouseholds')
    .mockResolvedValueOnce({
      households: [household],
      total: 2,
      next_cursor: 'page-2',
      limit: 100,
      members: [{ id: 1, household_id: 'h1', member_vcard_uid: 'alice-uid', role: 'adult' }],
    })
    .mockResolvedValueOnce({
      households: [{ ...household, id: 'h2', name: 'Later page household' }],
      total: 2,
      next_cursor: '',
      limit: 100,
      members: [{ id: 2, household_id: 'h2', member_vcard_uid: 'bob-uid', role: 'adult' }],
    });
  renderBlock();

  expect(await screen.findByRole('link', { name: 'Later page household' })).toBeInTheDocument();
  expect(await screen.findByRole('link', { name: 'Bob Brown' })).toBeInTheDocument();
  expect(spy).toHaveBeenLastCalledWith(
    expect.objectContaining({ member_vcard_uid: 'alice-uid', cursor: 'page-2' }),
  );
});
