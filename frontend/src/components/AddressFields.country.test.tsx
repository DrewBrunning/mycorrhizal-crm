import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import type { ContactAddress } from '../api/contacts';
import AddressFields from './AddressFields';

const favourites = vi.hoisted(() => ({ get: vi.fn<() => Promise<string[]>>() }));
vi.mock('../api/users', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/users')>()),
  getFavoriteCountries: favourites.get,
}));

afterEach(cleanup);
beforeEach(() => {
  favourites.get.mockResolvedValue([]);
});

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

function setup(initial: ContactAddress[]) {
  const onChange = vi.fn<(next: ContactAddress[]) => void>();
  render(<Harness initial={initial} onChange={onChange} />);
  return { last: () => onChange.mock.calls.at(-1)?.[0] as ContactAddress[] };
}

test('the Country field is a combobox', () => {
  setup([addr()]);
  expect(screen.getByRole('combobox', { name: 'Country' })).toBeInTheDocument();
});

const key = (el: HTMLElement, k: string) => fireEvent.keyDown(el, { key: k });

test('keyboard: type, ArrowDown, Enter writes the localized name and countryCode', () => {
  const { last } = setup([addr()]);
  const box = screen.getByRole('combobox', { name: 'Country' });
  fireEvent.change(box, { target: { value: 'germ' } });
  key(box, 'ArrowDown');
  key(box, 'Enter');
  expect(last()[0].country).toBe('Germany');
  expect(last()[0].countryCode).toBe('DE');
});

test('searchable by ISO code', async () => {
  setup([addr()]);
  const box = screen.getByRole('combobox', { name: 'Country' });
  fireEvent.change(box, { target: { value: 'jp' } });
  const list = await screen.findByRole('listbox');
  expect(within(list).getByText('Japan')).toBeInTheDocument();
});

test('favourites are listed first, in setting order', async () => {
  favourites.get.mockResolvedValue(['NZ', 'JP']);
  setup([addr()]);
  await waitFor(() => expect(favourites.get).toHaveBeenCalled());
  const box = screen.getByRole('combobox', { name: 'Country' });
  await waitFor(() => {
    fireEvent.mouseDown(box);
    const options = screen.getAllByRole('option');
    expect(options[0]).toHaveTextContent('New Zealand');
    expect(options[1]).toHaveTextContent('Japan');
  });
});

test('freeSolo: foreign text is kept as typed and keeps no stale code', async () => {
  const { last } = setup([addr({ country: 'Narnia' })]);
  const box = screen.getByRole('combobox', { name: 'Country' });
  expect(box).toHaveValue('Narnia');
  fireEvent.change(box, { target: { value: 'Narnia 2' } });
  expect(last()[0].country).toBe('Narnia 2');
  expect(last()[0].countryCode).toBeUndefined();
});

test('typing a full country name resolves its code', () => {
  const { last } = setup([addr()]);
  fireEvent.change(screen.getByRole('combobox', { name: 'Country' }), {
    target: { value: 'France' },
  });
  expect(last()[0].country).toBe('France');
  expect(last()[0].countryCode).toBe('FR');
});

test('an unrelated edit leaves country and countryCode untouched (#3202)', () => {
  const { last } = setup([addr({ country: 'United Kingdom', countryCode: 'GB' })]);
  fireEvent.change(screen.getByLabelText('City'), { target: { value: 'London' } });
  expect(last()[0]).toMatchObject({ city: 'London', country: 'United Kingdom', countryCode: 'GB' });
});

test('opening and closing the picker without choosing stores nothing new', () => {
  const { last } = setup([addr({ country: 'Atlantis', countryCode: 'ZZ' })]);
  const box = screen.getByRole('combobox', { name: 'Country' });
  fireEvent.mouseDown(box);
  key(box, 'Escape');
  fireEvent.blur(box);
  expect(last()).toBeUndefined();
});

test('emptying the field empties country and code', () => {
  const { last } = setup([addr({ country: 'France', countryCode: 'FR' })]);
  fireEvent.change(screen.getByRole('combobox', { name: 'Country' }), { target: { value: '' } });
  expect(last()[0].country).toBe('');
  expect(last()[0].countryCode).toBeUndefined();
});

test('Enter on free text keeps it as typed and picking an option by click writes both', async () => {
  const { last } = setup([addr({ country: 'Narnia' })]);
  const box = screen.getByRole('combobox', { name: 'Country' });
  key(box, 'Enter');
  expect(last()).toBeUndefined();
  fireEvent.change(box, { target: { value: 'Japan' } });
  const option = await screen.findByRole('option', { name: /Japan/ });
  fireEvent.click(option);
  expect(last()[0]).toMatchObject({ country: 'Japan', countryCode: 'JP' });
});
