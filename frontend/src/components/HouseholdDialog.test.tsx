import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import HouseholdDialog from './HouseholdDialog';

afterEach(cleanup);

function renderDialog(props: Partial<React.ComponentProps<typeof HouseholdDialog>> = {}) {
  const defaults: React.ComponentProps<typeof HouseholdDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  return render(<HouseholdDialog {...defaults} />);
}

test('create mode shows the name and type fields', () => {
  renderDialog();
  expect(screen.getByLabelText('Name *')).toBeInTheDocument();
  expect(screen.getByLabelText('Type *')).toBeInTheDocument();
});

test('requires a name before saving', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Name is required')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('saves with the entered name and selected type', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Smith Family' } });
  fireEvent.mouseDown(screen.getByLabelText('Type *'));
  fireEvent.click(await screen.findByText('Roommates'));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith({ name: 'Smith Family', type: 'roommates' });
});

test('edit mode pre-fills the existing household values', () => {
  renderDialog({
    household: { id: 'h1', created_at: '', updated_at: '', name: 'Apt 4B', type: 'roommates' },
  });
  expect(screen.getByLabelText('Name *')).toHaveValue('Apt 4B');
});

test('edit mode pre-fills the address and sends it back when changed', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({
    onSave,
    household: {
      id: 'h1',
      created_at: '',
      updated_at: '',
      name: 'Apt 4B',
      type: 'roommates',
      address: {
        components: [
          { kind: 'name', value: '1 Main St' },
          { kind: 'locality', value: 'Springfield' },
        ],
      },
    },
  });
  expect(screen.getByDisplayValue('1 Main St')).toBeInTheDocument();
  expect(screen.getByDisplayValue('Springfield')).toBeInTheDocument();

  fireEvent.change(screen.getByDisplayValue('Springfield'), { target: { value: 'Shelbyville' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  const sent = onSave.mock.calls[0][0];
  expect(sent.address.components).toEqual(
    expect.arrayContaining([
      { kind: 'name', value: '1 Main St' },
      { kind: 'locality', value: 'Shelbyville' },
    ]),
  );
});

test('an untouched address is omitted so the server keeps it', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({
    onSave,
    household: {
      id: 'h1',
      created_at: '',
      updated_at: '',
      name: 'Apt 4B',
      type: 'roommates',
      address: { components: [{ kind: 'name', value: '1 Main St' }] },
    },
  });
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Renamed' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith({ name: 'Renamed', type: 'roommates' });
});

test('removing the address sends an explicit null', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({
    onSave,
    household: {
      id: 'h1',
      created_at: '',
      updated_at: '',
      name: 'Apt 4B',
      type: 'roommates',
      address: { components: [{ kind: 'name', value: '1 Main St' }] },
    },
  });
  fireEvent.change(screen.getByDisplayValue('1 Main St'), { target: { value: '' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith({ name: 'Apt 4B', type: 'roommates', address: null });
});

test('edit mode offers Apply address to members only when the household has an address', () => {
  const onApplyAddress = vi.fn();
  const withAddress = {
    id: 'h1',
    created_at: '',
    updated_at: '',
    name: 'Apt 4B',
    type: 'roommates' as const,
    address: { components: [{ kind: 'name', value: '1 Main St' }] },
  };
  const { rerender } = renderDialog({ household: withAddress, onApplyAddress });
  fireEvent.click(screen.getByRole('button', { name: 'Apply address to members' }));
  expect(onApplyAddress).toHaveBeenCalledWith(withAddress);

  rerender(
    <HouseholdDialog
      open
      onClose={vi.fn()}
      onSave={vi.fn().mockResolvedValue(undefined)}
      onApplyAddress={onApplyAddress}
      household={{ ...withAddress, address: null }}
    />,
  );
  expect(screen.queryByRole('button', { name: 'Apply address to members' })).toBeNull();
});

const addressed = {
  id: 'h1',
  created_at: '',
  updated_at: '',
  name: 'Smith Family',
  type: 'family_unit' as const,
  address: {
    components: [
      { kind: 'name', value: '1 Main St' },
      { kind: 'locality', value: 'Springfield' },
    ],
  },
};
const APPLY = 'Apply address to members';
const SAVE_FIRST = 'Save your changes before applying the address';

test('Apply is enabled with no reason shown while the form is untouched', () => {
  renderDialog({ household: addressed, onApplyAddress: vi.fn() });

  expect(screen.getByRole('button', { name: APPLY })).toBeEnabled();
  expect(screen.getByRole('button', { name: APPLY })).not.toHaveAccessibleDescription();
  expect(screen.queryByText(SAVE_FIRST)).toBeNull();
});

test('editing the address disables Apply and says why', () => {
  const onApplyAddress = vi.fn();
  renderDialog({ household: addressed, onApplyAddress });

  fireEvent.change(screen.getByDisplayValue('1 Main St'), { target: { value: '2 Side St' } });

  const button = screen.getByRole('button', { name: APPLY });
  expect(button).toBeDisabled();
  expect(button).toHaveAccessibleDescription(SAVE_FIRST);
  expect(screen.getByText(SAVE_FIRST)).toBeVisible();
});
