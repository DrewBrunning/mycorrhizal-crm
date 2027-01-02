import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { deferred } from '../testSupport/dialogDismiss';
import { loseFocus, pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import { ApiError } from '../api/client';
import CircleTagEntityList, { type CircleTagEntityListItem } from './CircleTagEntityList';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

const items: CircleTagEntityListItem[] = [
  { id: '1', name: 'Close Friends', memberCount: 3 },
  { id: '2', name: 'Book Club', memberCount: 0 },
];

function renderList(props: Partial<React.ComponentProps<typeof CircleTagEntityList>> = {}) {
  const defaults: React.ComponentProps<typeof CircleTagEntityList> = {
    items,
    loading: false,
    newPlaceholder: 'New circle name',
    addLabel: 'Add Circle',
    emptyLabel: 'No circles yet.',
    memberCountLabel: (count) => `${count} member${count === 1 ? '' : 's'}`,
    deleteConfirmLabel: (name) => `Delete ${name}?`,
    onCreate: vi.fn().mockResolvedValue(undefined),
    onRename: vi.fn().mockResolvedValue(undefined),
    onDelete: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  return render(<CircleTagEntityList {...defaults} />);
}

afterEach(() => {
  vi.restoreAllMocks();
});

test('renders each item with its name and member count', () => {
  renderList();

  expect(screen.getByText('Close Friends')).toBeInTheDocument();
  expect(screen.getByText('3 members')).toBeInTheDocument();
  expect(screen.getByText('Book Club')).toBeInTheDocument();
  expect(screen.getByText('0 members')).toBeInTheDocument();
});

test('shows the empty label only when there are no items and loading has finished', () => {
  renderList({ items: [] });
  expect(screen.getByText('No circles yet.')).toBeInTheDocument();
});

test('while loading with no items yet, the empty label is not shown', () => {
  renderList({ items: [], loading: true });
  expect(screen.queryByText('No circles yet.')).not.toBeInTheDocument();
});

test('the add button is disabled until a non-blank name is entered', () => {
  renderList();

  const addButton = screen.getByRole('button', { name: 'Add Circle' });
  expect(addButton).toBeDisabled();

  fireEvent.change(screen.getByPlaceholderText('New circle name'), {
    target: { value: '   ' },
  });
  expect(addButton).toBeDisabled();

  fireEvent.change(screen.getByPlaceholderText('New circle name'), {
    target: { value: 'Neighbors' },
  });
  expect(addButton).not.toBeDisabled();
});

test('clicking Add creates the trimmed name and clears the input', async () => {
  const onCreate = vi.fn().mockResolvedValue(undefined);
  renderList({ onCreate });

  fireEvent.change(screen.getByPlaceholderText('New circle name'), {
    target: { value: '  Neighbors  ' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Add Circle' }));

  await waitFor(() => expect(onCreate).toHaveBeenCalledWith('Neighbors'));
  await waitFor(() =>
    expect((screen.getByPlaceholderText('New circle name') as HTMLInputElement).value).toBe(''),
  );
});

test('pressing Enter in the new-name field also creates the entity', async () => {
  const onCreate = vi.fn().mockResolvedValue(undefined);
  renderList({ onCreate });

  const input = screen.getByPlaceholderText('New circle name');
  fireEvent.change(input, { target: { value: 'Neighbors' } });
  fireEvent.keyDown(input, { key: 'Enter' });

  await waitFor(() => expect(onCreate).toHaveBeenCalledWith('Neighbors'));
});

test('pressing Enter with a blank new name does not create the entity', () => {
  const onCreate = vi.fn();
  renderList({ onCreate });

  const input = screen.getByPlaceholderText('New circle name');
  fireEvent.change(input, { target: { value: '   ' } });
  fireEvent.keyDown(input, { key: 'Enter' });

  expect(onCreate).not.toHaveBeenCalled();
});

test('clicking edit switches the row into an editable text field prefilled with the name', () => {
  renderList();

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);

  const editInput = screen.getByDisplayValue('Close Friends');
  expect(editInput).toBeInTheDocument();
});

test('saving an edit renames via onRename with the trimmed value', async () => {
  const onRename = vi.fn().mockResolvedValue(undefined);
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  const editInput = screen.getByDisplayValue('Close Friends');
  fireEvent.change(editInput, { target: { value: '  Best Friends  ' } });
  fireEvent.click(screen.getByLabelText('Save'));

  await waitFor(() => expect(onRename).toHaveBeenCalledWith('1', 'Best Friends'));
  await waitFor(() => expect(screen.queryByDisplayValue('Best Friends')).not.toBeInTheDocument());
});

test('pressing Escape while editing cancels without calling onRename', () => {
  const onRename = vi.fn();
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  const editInput = screen.getByDisplayValue('Close Friends');
  fireEvent.change(editInput, { target: { value: 'Changed' } });
  fireEvent.keyDown(editInput, { key: 'Escape' });

  expect(onRename).not.toHaveBeenCalled();
  expect(screen.getByText('Close Friends')).toBeInTheDocument();
});

test('pressing Enter while editing saves via onRename', async () => {
  const onRename = vi.fn().mockResolvedValue(undefined);
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  const editInput = screen.getByDisplayValue('Close Friends');
  fireEvent.change(editInput, { target: { value: 'Best Friends' } });
  fireEvent.keyDown(editInput, { key: 'Enter' });

  await waitFor(() => expect(onRename).toHaveBeenCalledWith('1', 'Best Friends'));
});

test('saving an edit with a blank name does not rename', () => {
  const onRename = vi.fn();
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  fireEvent.change(screen.getByDisplayValue('Close Friends'), { target: { value: '   ' } });
  fireEvent.click(screen.getByLabelText('Save'));

  expect(onRename).not.toHaveBeenCalled();
});

test('clicking cancel while editing discards the change', () => {
  const onRename = vi.fn();
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  fireEvent.change(screen.getByDisplayValue('Close Friends'), { target: { value: 'Changed' } });
  fireEvent.click(screen.getByLabelText('Cancel'));

  expect(onRename).not.toHaveBeenCalled();
  expect(screen.getByText('Close Friends')).toBeInTheDocument();
});

test('deleting requires window.confirm and calls onDelete with the id when confirmed', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const onDelete = vi.fn().mockResolvedValue(undefined);
  renderList({ onDelete });

  fireEvent.click(screen.getAllByLabelText(/^Delete\b/)[0]);

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith('Delete Close Friends?'));
  await waitFor(() => expect(onDelete).toHaveBeenCalledWith('1'));
});

test('shows a progress indicator while a confirmed delete is pending', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  let resolveDelete: () => void = () => {};
  const onDelete = vi.fn(
    () =>
      new Promise<void>((resolve) => {
        resolveDelete = resolve;
      }),
  );
  renderList({ onDelete });

  fireEvent.click(screen.getAllByLabelText(/^Delete\b/)[0]);

  await waitFor(() => expect(screen.getByRole('progressbar')).toBeInTheDocument());
  resolveDelete();
  await waitFor(() => expect(screen.queryByRole('progressbar')).not.toBeInTheDocument());
});

test('declining the confirm dialog does not call onDelete', () => {
  vi.spyOn(window, 'confirm').mockReturnValue(false);
  const onDelete = vi.fn();
  renderList({ onDelete });

  fireEvent.click(screen.getAllByLabelText(/^Delete\b/)[0]);

  expect(onDelete).not.toHaveBeenCalled();
});

// Issue #2362: a duplicate circle name is shown inline, in the user's language,
// next to the field -- not only as a transient snackbar -- and nothing is lost.
const duplicateError = () =>
  new ApiError(
    'A circle with this name already exists',
    'CONFLICT',
    409,
    undefined,
    undefined,
    'circle_already_exists',
  );

test('a duplicate-name create failure shows an inline error and keeps the typed name', async () => {
  const onCreate = vi.fn().mockRejectedValue(duplicateError());
  renderList({ onCreate });

  const input = screen.getByPlaceholderText('New circle name');
  fireEvent.change(input, { target: { value: 'Work' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add Circle' }));

  expect(await screen.findByText('A circle with this name already exists')).toBeInTheDocument();
  expect(input).toHaveValue('Work');
  expect(input).toHaveAttribute('aria-invalid', 'true');

  // Editing the name clears the stale error.
  fireEvent.change(input, { target: { value: 'Work 2' } });
  expect(screen.queryByText('A circle with this name already exists')).not.toBeInTheDocument();
});

test('a duplicate-name rename failure shows an inline error and stays in edit mode', async () => {
  const onRename = vi.fn().mockRejectedValue(duplicateError());
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  fireEvent.change(screen.getByDisplayValue('Close Friends'), { target: { value: 'Book Club' } });
  fireEvent.click(screen.getByLabelText('Save'));

  expect(await screen.findByText('A circle with this name already exists')).toBeInTheDocument();
  expect(screen.getByDisplayValue('Book Club')).toBeInTheDocument();
});

test('other create failures do not render an inline duplicate message', async () => {
  const onCreate = vi.fn().mockRejectedValue(new ApiError('boom', 'INTERNAL_ERROR', 500));
  renderList({ onCreate });

  fireEvent.change(screen.getByPlaceholderText('New circle name'), { target: { value: 'Work' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add Circle' }));

  await waitFor(() => expect(onCreate).toHaveBeenCalled());
  expect(screen.queryByText('A circle with this name already exists')).not.toBeInTheDocument();
});

test('other rename failures do not render an inline duplicate message and stay in edit mode', async () => {
  const onRename = vi.fn().mockRejectedValue(new ApiError('boom', 'INTERNAL_ERROR', 500));
  renderList({ onRename });

  fireEvent.click(screen.getAllByLabelText(/^Edit\b/)[0]);
  fireEvent.change(screen.getByDisplayValue('Close Friends'), { target: { value: 'Work' } });
  fireEvent.click(screen.getByLabelText('Save'));

  await waitFor(() => expect(onRename).toHaveBeenCalledWith('1', 'Work'));
  expect(screen.queryByText('A circle with this name already exists')).not.toBeInTheDocument();
  expect(screen.queryByText('boom')).not.toBeInTheDocument();
  expect(screen.getByDisplayValue('Work')).toBeInTheDocument();
});

test('a failed create returns focus to the add button', async () => {
  const request = deferred<void>();
  renderList({ onCreate: () => request.promise });
  fireEvent.change(screen.getByPlaceholderText('New circle name'), { target: { value: 'Gym' } });
  const button = screen.getByRole('button', { name: 'Add Circle' });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});

test('a failed rename returns focus to the save button', async () => {
  const request = deferred<void>();
  renderList({ onRename: () => request.promise });
  fireEvent.click(screen.getAllByRole('button', { name: /^(Edit|Rename)\b/ })[0]);
  const button = screen.getByRole('button', { name: /^Save\b/ });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});

// The caller reports a failed delete itself and resolves: the row stays.
test('a failed delete returns focus to the delete button', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  const request = deferred<void>();
  renderList({ onDelete: () => request.promise });
  const button = screen.getAllByRole('button', { name: /^Delete\b/ })[0];

  button.focus();
  fireEvent.click(button);
  await loseFocus(button);
  request.resolve();

  await waitFor(() => expect(button).toHaveFocus());
});
