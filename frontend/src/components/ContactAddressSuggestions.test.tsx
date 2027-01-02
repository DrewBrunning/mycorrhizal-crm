import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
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
      applyCalls.push({
        method,
        url: String(url),
        body: init?.body as string | undefined,
      });
      return Promise.resolve({
        ok: true,
        json: async () => ({ message: 'ok' }),
      });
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
      json: async () => ({
        error: { code: 'INTERNAL', message: 'apply failed' },
      }),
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

// #4441: a failed apply was swallowed, and a successful one removed the row
// that held keyboard focus.
const second: ContactAddressSuggestion = {
  ...suggestion,
  contact_vcard_uid: 'charlie-uid',
  contact_name: 'Charlie Clark',
};
const third: ContactAddressSuggestion = {
  ...suggestion,
  contact_vcard_uid: 'dana-uid',
  contact_name: 'Dana Drake',
};

const applyButtonOf = (name: string) =>
  within(screen.getByText(name).closest('.MuiPaper-root') as HTMLElement).getByRole('button');

function pressApply(name: string) {
  const button = applyButtonOf(name);
  button.focus();
  expect(button).toHaveFocus();
  fireEvent.click(button);
}

const errorAlert = () => document.querySelector('.MuiAlert-colorError');

const serverError = {
  ok: false,
  status: 500,
  statusText: 'Server Error',
  json: async () => ({ error: { code: 'INTERNAL', message: 'apply failed' } }),
};

test('a failed apply shows the error, and the next attempt clears it (#4441)', async () => {
  let finishRetry!: (value: unknown) => void;
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(serverError)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishRetry = resolve;
        }),
      ),
  );
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);

  pressApply('Alice Anderson');
  await waitFor(() => expect(errorAlert()).toHaveTextContent('apply failed'));
  expect(errorAlert()).toHaveAttribute('role', 'alert');
  expect(applyButtonOf('Alice Anderson')).toBeEnabled();

  // Cleared as soon as the retry starts, not only once it succeeds.
  pressApply('Alice Anderson');
  await waitFor(() => expect(errorAlert()).toBeNull());
  expect(screen.getByText('Alice Anderson')).toBeInTheDocument();

  finishRetry({ ok: true, json: async () => ({ message: 'ok' }) });
  expect(await screen.findByText('Address added')).toBeInTheDocument();
  expect(errorAlert()).toBeNull();
});

test('a failed apply never shows developer error text (#4441)', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('kaboom internals')));
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);

  pressApply('Alice Anderson');

  await waitFor(() => expect(errorAlert()).not.toBeNull());
  expect(errorAlert()?.textContent?.trim()).toBeTruthy();
  expect(screen.queryByText(/kaboom internals/)).not.toBeInTheDocument();
});

test('applying moves focus to the next row, the previous row, then the heading (#4441)', async () => {
  stubApply([]);
  render(<ContactAddressSuggestions suggestions={[suggestion, second, third]} loading={false} />);

  pressApply('Alice Anderson');
  await waitFor(() => expect(screen.queryByText('Alice Anderson')).not.toBeInTheDocument());
  await waitFor(() => expect(applyButtonOf('Charlie Clark')).toHaveFocus());

  pressApply('Dana Drake');
  await waitFor(() => expect(screen.queryByText('Dana Drake')).not.toBeInTheDocument());
  await waitFor(() => expect(applyButtonOf('Charlie Clark')).toHaveFocus());

  pressApply('Charlie Clark');
  await waitFor(() => expect(screen.queryByText('Charlie Clark')).not.toBeInTheDocument());
  await waitFor(() => expect(screen.getByRole('heading', { level: 3 })).toHaveFocus());
});

test('a failed apply does not move focus when the list changes later (#4441)', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(serverError));
  const list = (suggestions: ContactAddressSuggestion[]) => (
    <>
      <button type="button">elsewhere</button>
      <ContactAddressSuggestions suggestions={suggestions} loading={false} />
    </>
  );
  const { rerender } = render(list([suggestion, second]));

  pressApply('Alice Anderson');
  expect(applyButtonOf('Alice Anderson')).toBeDisabled();
  await waitFor(() => expect(applyButtonOf('Alice Anderson')).toBeEnabled());

  screen.getByText('elsewhere').focus();
  rerender(list([second, third]));
  expect(await screen.findByText('Dana Drake')).toBeInTheDocument();
  expect(screen.getByText('elsewhere')).toHaveFocus();
});

test('a failed apply returns focus to its button', async () => {
  const gate = deferred<never>();
  vi.stubGlobal(
    'fetch',
    vi.fn(() => gate.promise),
  );
  render(<ContactAddressSuggestions suggestions={[suggestion]} loading={false} />);
  const button = await screen.findByRole('button', { name: 'Apply' });

  await pressAndLoseFocus(button);
  gate.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});
