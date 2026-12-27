import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import type { ContactAddressSuggestion } from '../api/dataSuggestions';
import ContactAddressSuggestions from './ContactAddressSuggestions';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const suggestion: ContactAddressSuggestion = {
  contact_vcard_uid: 'alice-uid',
  contact_name: 'Alice Anderson',
  source_kind: 'relationship',
  source_id: 'bob-uid',
  source_name: 'Bob Brown',
  relation_type: 'spouse_of',
  address: {
    components: [
      { kind: 'name', value: '123 Main St' },
      { kind: 'locality', value: 'Springfield' },
      { kind: 'region', value: 'IL' },
      { kind: 'postcode', value: '62704' },
    ],
  },
  address_key: '123 main st|springfield|il|62704',
};

function stubApply(applyCalls: { method: string; url: string; body?: string }[]) {
  const fetchMock = vi.fn().mockImplementation((url: string, init?: RequestInit) => {
    const method = init?.method || 'GET';
    if (method === 'POST' && String(url).includes('/address-suggestions/apply')) {
      applyCalls.push({ method, url: String(url), body: init?.body as string | undefined });
      return Promise.resolve({ ok: true, json: async () => ({ message: 'ok' }) });
    }
    return Promise.reject(new Error(`unexpected fetch: ${method} ${url}`));
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

test('renders contact, formatted address, and the reason for the suggestion without fetching', async () => {
  const fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);

  expect(await screen.findByText('Alice Anderson')).toBeInTheDocument();
  expect(screen.getByText('123 Main St, Springfield, IL, 62704')).toBeInTheDocument();
  expect(screen.getByText('Shared with Bob Brown (Spouse)')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Apply' })).toBeInTheDocument();
  expect(fetchMock).not.toHaveBeenCalled();
});

test('renders a household reason', async () => {
  const householdSuggestion: ContactAddressSuggestion = {
    ...suggestion,
    source_kind: 'household',
    source_id: 'home-id',
    source_name: 'The Anderson Home',
    relation_type: undefined,
  };
  render(<ContactAddressSuggestions suggestions={[householdSuggestion]} loading={false} />);

  expect(await screen.findByText('Household: The Anderson Home')).toBeInTheDocument();
});

// The backend serializes ContactAddressSuggestion.Address with
// `components,omitempty`, so a source address with no non-empty flat fields
// (e.g. an all-empty address row on a related contact) arrives as
// `address: {}` — no `components`, no `full`. formatSuggestionAddress must
// not throw on that shape, or the whole Data page lands in the ErrorBoundary
// as soon as it opens.
test('does not crash when a suggestion address has no components', async () => {
  const bare: ContactAddressSuggestion = {
    ...suggestion,
    address: {},
    address_key: 'a|b|c',
  };
  render(<ContactAddressSuggestions suggestions={[bare]} loading={false} />);

  expect(await screen.findByText('Alice Anderson')).toBeInTheDocument();
});

test('shows the empty state when there are no suggestions', async () => {
  render(<ContactAddressSuggestions suggestions={[]} loading={false} />);

  expect(await screen.findByText('No address suggestions right now.')).toBeInTheDocument();
});

test('shows the loading state while a scan is in flight', async () => {
  render(<ContactAddressSuggestions suggestions={[]} loading={true} />);

  expect(await screen.findByText('Loading…')).toBeInTheDocument();
  expect(screen.queryByText('No address suggestions right now.')).not.toBeInTheDocument();
});

test('apply posts the suggestion identity and removes the applied row without scanning', async () => {
  const applyCalls: { method: string; url: string; body?: string }[] = [];
  const fetchMock = stubApply(applyCalls);
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);

  const applyButton = await screen.findByRole('button', { name: 'Apply' });
  applyButton.click();

  await waitFor(() => {
    expect(applyCalls).toHaveLength(1);
  });
  expect(applyCalls[0]).toEqual({
    method: 'POST',
    url: expect.stringContaining('/contacts/address-suggestions/apply'),
    body: expect.stringContaining('"contact_vcard_uid":"alice-uid"'),
  });
  expect(await screen.findByText('Address added')).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByText('Alice Anderson')).not.toBeInTheDocument());
  expect(fetchMock).toHaveBeenCalledTimes(1);
});

test('a failed apply leaves the suggestion in place', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue({
      ok: false,
      status: 500,
      statusText: 'Server Error',
      json: async () => ({ error: { code: 'INTERNAL', message: 'apply failed' } }),
    }),
  );
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);

  screen.getByRole('button', { name: 'Apply' }).click();

  await waitFor(() => expect(screen.getByRole('button', { name: 'Apply' })).toBeEnabled());
  expect(screen.getByText('Alice Anderson')).toBeInTheDocument();
  expect(screen.queryByText('Address added')).not.toBeInTheDocument();
});

test('new suggestions from a later scan replace the previous list', async () => {
  const replacement: ContactAddressSuggestion = {
    ...suggestion,
    contact_vcard_uid: 'charlie-uid',
    contact_name: 'Charlie Clark',
    address_key: '456 oak st|springfield|il|62704',
  };
  const { rerender } = render(
    <ContactAddressSuggestions suggestions={[suggestion]} loading={false} />,
  );
  expect(await screen.findByText('Alice Anderson')).toBeInTheDocument();

  rerender(<ContactAddressSuggestions suggestions={[replacement]} loading={false} />);

  expect(await screen.findByText('Charlie Clark')).toBeInTheDocument();
  expect(screen.queryByText('Alice Anderson')).not.toBeInTheDocument();
});
