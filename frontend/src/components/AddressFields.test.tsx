import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import type { ContactAddress } from '../api/contacts';
import { UserFacingError } from '../utils/userFacingError';
import AddressFields from './AddressFields';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

const addr = (patch: Partial<ContactAddress> = {}): ContactAddress => ({
  type: 'home',
  street: '',
  city: '',
  region: '',
  postal: '',
  country: '',
  pobox: '',
  apartment: '',
  floor: '',
  ...patch,
});

// Controlled harness so edits flow back into the component the way a real
// form does; `onChange` records every emitted value.
function Harness({
  initial,
  onChange,
}: {
  initial: ContactAddress[];
  onChange: (next: ContactAddress[]) => void;
}) {
  const [value, setValue] = useState(initial);
  return (
    <AddressFields
      label="Addresses"
      value={value}
      onChange={(next) => {
        onChange(next);
        setValue(next);
      }}
    />
  );
}

function renderFields(initial: ContactAddress[] = []) {
  const onChange = vi.fn<(next: ContactAddress[]) => void>();
  render(<Harness initial={initial} onChange={onChange} />);
  const last = () => onChange.mock.calls.at(-1)?.[0];
  return { onChange, last };
}

test('renders the label and no address rows when empty', () => {
  renderFields();
  expect(screen.getByText('Addresses')).toBeInTheDocument();
  expect(screen.queryByLabelText('Street')).not.toBeInTheDocument();
});

test('Add appends an empty home address', () => {
  const { last } = renderFields();
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  expect(last()).toEqual([addr()]);
  expect(screen.getByLabelText('Street')).toHaveValue('');
});

test('editing each field patches only that address', () => {
  const { last } = renderFields([addr({ street: 'Old St' }), addr({ city: 'Keep' })]);
  const [first] = screen.getAllByLabelText('Street');
  fireEvent.change(first, { target: { value: '1 Main St' } });
  fireEvent.change(screen.getAllByLabelText('City')[0], { target: { value: 'Springfield' } });
  fireEvent.change(screen.getAllByLabelText('State / Region')[0], { target: { value: 'IL' } });
  fireEvent.change(screen.getAllByLabelText('Postal Code')[0], { target: { value: '62701' } });
  fireEvent.change(screen.getAllByLabelText('Country')[0], { target: { value: 'US' } });
  fireEvent.change(screen.getAllByLabelText('Lived here from (year)')[0], {
    target: { value: '2019' },
  });
  fireEvent.change(screen.getAllByLabelText('Until (year)')[0], { target: { value: '2024' } });

  expect(last()).toEqual([
    addr({
      street: '1 Main St',
      city: 'Springfield',
      region: 'IL',
      postal: '62701',
      country: 'US',
      periodStartYear: '2019',
      periodEndYear: '2024',
    }),
    addr({ city: 'Keep' }),
  ]);
});

test('PO box / apartment / floor are hidden until revealed, then editable', () => {
  const { last } = renderFields([addr()]);
  expect(screen.queryByLabelText('PO Box')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Additional fields' }));
  fireEvent.change(screen.getByLabelText('PO Box'), { target: { value: '12' } });
  fireEvent.change(screen.getByLabelText('Apartment / Suite'), { target: { value: '4B' } });
  fireEvent.change(screen.getByLabelText('Floor'), { target: { value: '3' } });

  expect(last()).toEqual([addr({ pobox: '12', apartment: '4B', floor: '3' })]);
  expect(screen.queryByRole('button', { name: 'Additional fields' })).not.toBeInTheDocument();
});

test('an imported address that already carries an additional part shows them without a toggle (T80)', () => {
  renderFields([addr({ apartment: 'Suite 9' }), addr()]);
  expect(screen.getByLabelText('Apartment / Suite')).toHaveValue('Suite 9');
  // Only the second (empty) address still offers the toggle.
  expect(screen.getAllByRole('button', { name: 'Additional fields' })).toHaveLength(1);
});

test('whitespace-only additional parts do not count as present', () => {
  renderFields([addr({ pobox: '   ' })]);
  expect(screen.getByRole('button', { name: 'Additional fields' })).toBeInTheDocument();
});

test('the revealed state follows the row, not the index, when an earlier row is removed', () => {
  const { last } = renderFields([addr({ street: 'A' }), addr({ street: 'B' })]);
  // Reveal the second row's additional fields.
  fireEvent.click(screen.getAllByRole('button', { name: 'Additional fields' })[1]);
  expect(screen.getAllByLabelText('PO Box')).toHaveLength(1);

  // Remove the first row: the remaining row (B) keeps its revealed state.
  fireEvent.click(screen.getAllByRole('button', { name: /^Delete\b/ })[0]);
  expect(last()).toEqual([addr({ street: 'B' })]);
  expect(screen.getByLabelText('Street')).toHaveValue('B');
  expect(screen.getByLabelText('PO Box')).toBeInTheDocument();
});

test('removing a row that was never revealed leaves the other row collapsed', () => {
  renderFields([addr({ street: 'A' }), addr({ street: 'B' })]);
  fireEvent.click(screen.getAllByRole('button', { name: 'Additional fields' })[0]);
  fireEvent.click(screen.getAllByRole('button', { name: /^Delete\b/ })[0]);
  expect(screen.getByLabelText('Street')).toHaveValue('B');
  expect(screen.queryByLabelText('PO Box')).not.toBeInTheDocument();
});

test('typing a custom type label stores it verbatim; picking a standard one trims', () => {
  const { last } = renderFields([addr()]);
  const typeInput = screen.getByLabelText('Type');
  fireEvent.change(typeInput, { target: { value: 'Cabin' } });
  expect(last()?.[0].type).toBe('Cabin');

  fireEvent.change(typeInput, { target: { value: '' } });
  fireEvent.keyDown(typeInput, { key: 'ArrowDown' });
  const listbox = screen.getByRole('listbox');
  fireEvent.click(within(listbox).getAllByRole('option')[0]);
  const picked = last()?.[0].type;
  expect(picked).toBeTruthy();
  expect(picked).toBe(picked?.trim());
});

// --- ADR 0031 / issue #1286: coordinates + "find coordinates" ---------------

const geocodeMock = vi.hoisted(() => vi.fn());
beforeEach(() => geocodeMock.mockReset());
vi.mock('../api/map', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/map')>()),
  geocodeDraft: geocodeMock,
}));

function renderWithContact(
  initial: ContactAddress[],
  { contactId }: { contactId?: number } = { contactId: 7 },
) {
  const onChange = vi.fn<(next: ContactAddress[]) => void>();
  function H() {
    const [value, setValue] = useState(initial);
    return (
      <AddressFields
        label="Addresses"
        value={value}
        contactId={contactId}
        onChange={(next) => {
          onChange(next);
          setValue(next);
        }}
      />
    );
  }
  render(<H />);
  return { last: () => onChange.mock.calls.at(-1)?.[0], onChange };
}

const findButton = () => screen.getByRole('button', { name: 'Find coordinates' });
const coordField = () => screen.getByLabelText('Coordinates (latitude, longitude)');

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => {
    resolve = r;
  });
  return { promise, resolve };
}

test('shows stored coordinates as a readable "lat, lng" pair', () => {
  renderWithContact([addr({ id: 'a', coordinates: 'geo:51.5007,-0.1246' })]);
  expect(coordField()).toHaveValue('51.5007, -0.1246');
});

test('shows an unparseable stored value verbatim rather than hiding it', () => {
  renderWithContact([addr({ id: 'a', coordinates: 'geo:nonsense' })]);
  expect(coordField()).toHaveValue('geo:nonsense');
  expect(screen.getByText(/Enter latitude/)).toBeInTheDocument();
});

test('a valid typed pair is committed as a geo: URI', () => {
  const { last } = renderWithContact([addr({ id: 'a' })]);
  fireEvent.change(coordField(), { target: { value: '12.5, -45.25' } });
  expect(last()?.[0].coordinates).toBe('geo:12.5,-45.25');
  expect(coordField()).toHaveValue('12.5, -45.25');
});

test('an invalid or out-of-range pair is flagged and not committed', () => {
  const { last } = renderWithContact([addr({ id: 'a', coordinates: 'geo:1,2' })]);
  fireEvent.change(coordField(), { target: { value: '95, 10' } });
  expect(screen.getByText(/Enter latitude/)).toBeInTheDocument();
  expect(coordField()).toHaveValue('95, 10');
  // nothing committed for the bad text: the previous value stays
  expect(last()).toBeUndefined();
});

test('clearing the field removes the coordinates', () => {
  const { last } = renderWithContact([addr({ id: 'a', coordinates: 'geo:1,2' })]);
  fireEvent.change(coordField(), { target: { value: '' } });
  expect(last()?.[0].coordinates).toBeUndefined();
  expect(screen.queryByText(/Enter latitude/)).not.toBeInTheDocument();
});

test('find coordinates geocodes the draft address and fills the field', async () => {
  geocodeMock.mockResolvedValueOnce({
    coordinates: 'geo:48.85,2.35',
    cached: false,
  });
  const { last } = renderWithContact([addr({ id: 'a', street: '1 Rue' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(last()?.[0].coordinates).toBe('geo:48.85,2.35'));
  expect(geocodeMock).toHaveBeenCalledWith(7, {
    street: '1 Rue',
    city: '',
    region: '',
    postal: '',
    country: '',
  });
  expect(coordField()).toHaveValue('48.85, 2.35');
});

// The bug this covers: the button used to require a saved address id, so a
// brand-new row had to be saved (and the form re-entered) before it could be
// geocoded. The draft lookup geocodes the text as typed.
test('a new address with no id can be geocoded without saving first', async () => {
  geocodeMock.mockResolvedValueOnce({ coordinates: 'geo:51.5,-0.12', cached: false });
  const { last } = renderWithContact([addr({ street: '10 Downing St', city: 'London' })]);
  expect(findButton()).toBeEnabled();
  fireEvent.click(findButton());
  await waitFor(() => expect(last()?.[0].coordinates).toBe('geo:51.5,-0.12'));
  expect(geocodeMock).toHaveBeenCalledWith(7, {
    street: '10 Downing St',
    city: 'London',
    region: '',
    postal: '',
    country: '',
  });
});

test('the draft lookup carries unsaved text edits to the geocoder', async () => {
  geocodeMock.mockResolvedValueOnce({ coordinates: 'geo:1,2', cached: false });
  renderWithContact([addr({ id: 'a', street: 'Old St' })]);
  fireEvent.change(screen.getByLabelText('Street'), { target: { value: 'New St' } });
  fireEvent.click(findButton());
  await waitFor(() =>
    expect(geocodeMock).toHaveBeenCalledWith(7, expect.objectContaining({ street: 'New St' })),
  );
});

test('find coordinates overrides a half-typed draft with the result', async () => {
  geocodeMock.mockResolvedValueOnce({ coordinates: 'geo:1,2', cached: true });
  renderWithContact([addr({ id: 'a' })]);
  fireEvent.change(coordField(), { target: { value: '9,' } });
  fireEvent.click(findButton());
  await waitFor(() => expect(coordField()).toHaveValue('1, 2'));
});

test('is disabled while a lookup is in flight', async () => {
  let resolve!: (v: unknown) => void;
  geocodeMock.mockReturnValueOnce(new Promise((r) => (resolve = r)));
  renderWithContact([addr({ id: 'a' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(findButton()).toBeDisabled());
  resolve({ coordinates: 'geo:1,2', cached: false });
  await waitFor(() => expect(findButton()).toBeEnabled());
});

test('a failed lookup shows the error and leaves coordinates alone, then clears on retry', async () => {
  geocodeMock.mockRejectedValueOnce(new UserFacingError('the provider could not be reached'));
  const { last } = renderWithContact([addr({ id: 'a' })]);
  fireEvent.click(findButton());
  expect(await screen.findByRole('alert')).toHaveTextContent('the provider could not be reached');
  expect(last()).toBeUndefined();
  expect(findButton()).toBeEnabled();

  geocodeMock.mockResolvedValueOnce({ coordinates: 'geo:1,2', cached: false });
  fireEvent.click(findButton());
  await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument());
});

test('a failure with no message falls back to a generic one', async () => {
  geocodeMock.mockRejectedValueOnce(new UserFacingError(''));
  renderWithContact([addr({ id: 'a' })]);
  fireEvent.click(findButton());
  expect(await screen.findByRole('alert')).toHaveTextContent(
    'Could not find coordinates for this address.',
  );
});

test.each(['private', 'secret'] as const)(
  'blocks find coordinates for a %s address with a visible reason',
  (sensitivity) => {
    renderWithContact([addr({ id: 'a', sensitivity })]);
    expect(findButton()).toBeDisabled();
    expect(screen.getByText(/never sent to the geocoder/)).toBeInTheDocument();
    fireEvent.click(findButton());
    expect(geocodeMock).not.toHaveBeenCalled();
    // manual entry still works for a sensitive address
    fireEvent.change(coordField(), { target: { value: '1, 2' } });
    expect(coordField()).toHaveValue('1, 2');
  },
);

test('a normal-sensitivity address is not blocked', () => {
  renderWithContact([addr({ id: 'a', sensitivity: 'normal' })]);
  expect(findButton()).toBeEnabled();
  expect(screen.queryByText(/never sent to the geocoder/)).not.toBeInTheDocument();
});

test('without a contact id the action is disabled (no ownership anchor)', () => {
  renderWithContact([addr({ id: 'a' })], {});
  expect(findButton()).toBeDisabled();
});

test('a sensitive address is still blocked even when unsaved', () => {
  renderWithContact([addr({ sensitivity: 'private' })]);
  expect(findButton()).toBeDisabled();
  expect(screen.getByText(/never sent to the geocoder/)).toBeInTheDocument();
});

// --- Per-address sensitivity picker (ADR 0031) ---

const sensitivitySelect = () => screen.getByRole('combobox', { name: 'Sensitivity' });

function chooseSensitivity(label: 'Normal' | 'Private' | 'Secret') {
  fireEvent.mouseDown(sensitivitySelect());
  fireEvent.click(within(screen.getByRole('listbox')).getByRole('option', { name: label }));
}

test('an address with no sensitivity shows Normal with its explanation', () => {
  renderWithContact([addr({ id: 'a' })]);
  expect(sensitivitySelect()).toHaveTextContent('Normal');
  expect(screen.getByText('Shared and exported like any other address.')).toBeInTheDocument();
});

test.each(['Private', 'Secret'] as const)('choosing %s emits it in the value', (label) => {
  const { last } = renderWithContact([addr({ id: 'a', street: '1 Main St' })]);
  chooseSensitivity(label);
  expect(last()?.[0]).toMatchObject({
    id: 'a',
    street: '1 Main St',
    sensitivity: label.toLowerCase(),
  });
  expect(sensitivitySelect()).toHaveTextContent(label);
  expect(screen.getByText(/ithheld from sync, exports, shares and MCP/)).toBeInTheDocument();
});

test('an existing sensitivity is shown and preserved through unrelated edits', () => {
  const { last } = renderWithContact([addr({ id: 'a', sensitivity: 'secret' })]);
  expect(sensitivitySelect()).toHaveTextContent('Secret');
  fireEvent.change(screen.getByLabelText('City'), { target: { value: 'Oslo' } });
  expect(last()?.[0]).toMatchObject({ city: 'Oslo', sensitivity: 'secret' });
});

test('moving back to Normal emits an explicit normal', () => {
  const { last } = renderWithContact([addr({ id: 'a', sensitivity: 'private' })]);
  chooseSensitivity('Normal');
  expect(last()?.[0].sensitivity).toBe('normal');
});

test('changing sensitivity updates Find coordinates live', () => {
  renderWithContact([addr({ id: 'a' })]);
  expect(findButton()).toBeEnabled();
  chooseSensitivity('Private');
  expect(findButton()).toBeDisabled();
  expect(screen.getByText(/never sent to the geocoder/)).toBeInTheDocument();
  chooseSensitivity('Normal');
  expect(findButton()).toBeEnabled();
  expect(screen.queryByText(/never sent to the geocoder/)).not.toBeInTheDocument();
});

// Issue #2920: the geocode failure used `err instanceof Error && err.message ?
// err.message : …`, a raw-message shape the first lint missed, so a network
// failure showed the browser's "Failed to fetch".
test('a network failure shows the localized network message, not "Failed to fetch"', async () => {
  geocodeMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));
  renderWithContact([addr({ id: 'a' })]);
  fireEvent.click(findButton());
  expect(await screen.findByRole('alert')).toHaveTextContent(
    "Couldn't reach the server. Check your connection and try again.",
  );
  expect(screen.queryByText(/Failed to fetch/)).not.toBeInTheDocument();
});

// --- Issue #4113: geocode responses must not apply a stale snapshot/index ---

test('geocode response preserves edits made while it was in flight', async () => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { last } = renderWithContact([addr({ id: 'a', street: 'Old St' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Street'), { target: { value: 'New St' } });
  pending.resolve({ coordinates: 'geo:1,2', cached: false });
  expect(await screen.findByRole('alert')).toHaveTextContent(
    'The address changed. Find coordinates again.',
  );
  expect(screen.getByLabelText('Street')).toHaveValue('New St');
  expect(last()?.[0].coordinates).toBeUndefined();
  expect(coordField()).toHaveValue('');
});

test.each([
  ['City', 'city'],
  ['State / Region', 'region'],
  ['Postal Code', 'postal'],
  ['Country', 'country'],
] as const)('geocode response is dropped when %s changes while in flight', async (label, field) => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { last } = renderWithContact([addr({ id: 'a', [field]: 'Old' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText(label), { target: { value: 'New' } });
  pending.resolve({ coordinates: 'geo:1,2', cached: false });
  expect(await screen.findByRole('alert')).toHaveTextContent(
    'The address changed. Find coordinates again.',
  );
  expect(screen.getAllByLabelText(label)[0]).toHaveValue('New');
  expect(last()?.[0].coordinates).toBeUndefined();
});

test('geocode response preserves a type-only edit made while it was in flight', async () => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { last } = renderWithContact([addr({ id: 'a', street: '1 Rue', type: 'home' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'Cabin' } });
  pending.resolve({ coordinates: 'geo:48.85,2.35', cached: false });
  await waitFor(() => expect(last()?.[0].coordinates).toBe('geo:48.85,2.35'));
  expect(last()?.[0].type).toBe('Cabin');
  expect(screen.getByLabelText('Type')).toHaveValue('Cabin');
  expect(coordField()).toHaveValue('48.85, 2.35');
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});

test('geocode response preserves edits to another row made while it was in flight', async () => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { last } = renderWithContact([
    addr({ id: 'a', street: 'First St' }),
    addr({ id: 'b', street: 'Second St' }),
  ]);
  fireEvent.click(screen.getAllByRole('button', { name: 'Find coordinates' })[1]);
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.change(screen.getAllByLabelText('Street')[0], { target: { value: 'First Edited' } });
  pending.resolve({ coordinates: 'geo:2,3', cached: false });
  await waitFor(() => expect(last()?.[1].coordinates).toBe('geo:2,3'));
  expect(last()?.[0].street).toBe('First Edited');
  expect(screen.getAllByLabelText('Street')[0]).toHaveValue('First Edited');
  expect(screen.getAllByLabelText('Street')[1]).toHaveValue('Second St');
  expect(screen.getAllByLabelText('Coordinates (latitude, longitude)')[0]).toHaveValue('');
  expect(screen.getAllByLabelText('Coordinates (latitude, longitude)')[1]).toHaveValue('2, 3');
});

test('geocode response does not target a shifted/removed row', async () => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { last } = renderWithContact([
    addr({ id: 'a', street: 'First St' }),
    addr({ id: 'b', street: 'Second St' }),
  ]);
  fireEvent.click(screen.getAllByRole('button', { name: 'Find coordinates' })[1]);
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.click(screen.getAllByRole('button', { name: /^Delete\b/ })[0]);
  pending.resolve({ coordinates: 'geo:2,3', cached: false });
  await waitFor(() => expect(last()?.[0].coordinates).toBe('geo:2,3'));
  expect(last()).toHaveLength(1);
  expect(last()?.[0].street).toBe('Second St');
  expect(screen.getByLabelText('Street')).toHaveValue('Second St');
  expect(coordField()).toHaveValue('2, 3');
});

test('removing the row while its geocode request is pending drops the response', async () => {
  const pending = deferred<{ coordinates: string; cached: boolean }>();
  geocodeMock.mockReturnValueOnce(pending.promise);
  const { onChange } = renderWithContact([addr({ id: 'a', street: 'Only St' })]);
  fireEvent.click(findButton());
  await waitFor(() => expect(geocodeMock).toHaveBeenCalled());

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  expect(onChange).toHaveBeenCalledTimes(1);
  await act(async () => {
    pending.resolve({ coordinates: 'geo:1,2', cached: false });
    await pending.promise;
  });
  expect(onChange).toHaveBeenCalledTimes(1);
  expect(screen.queryByLabelText('Street')).not.toBeInTheDocument();
  expect(screen.queryByRole('alert')).not.toBeInTheDocument();
});
