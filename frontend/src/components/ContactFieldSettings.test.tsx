import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import {
  getEnabledContactFields,
  getHideEmptyFields,
  updateEnabledContactFields,
  updateHideEmptyFields,
} from '../api/users';
import { UserFacingError } from '../utils/userFacingError';
import ContactFieldSettings from './ContactFieldSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('../api/users', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/users')>();
  return {
    ...actual,
    getEnabledContactFields: vi.fn(),
    updateEnabledContactFields: vi.fn(),
    getHideEmptyFields: vi.fn(),
    updateHideEmptyFields: vi.fn(),
  };
});

beforeEach(() => {
  vi.mocked(getEnabledContactFields).mockReset();
  vi.mocked(updateEnabledContactFields).mockReset();
  vi.mocked(getHideEmptyFields).mockReset().mockResolvedValue(false);
  vi.mocked(updateHideEmptyFields).mockReset();
});

test('shows a loading state, then the group headers and switches once fields load', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);

  render(<ContactFieldSettings />);

  expect(screen.getByText('Loading…')).toBeInTheDocument();

  await waitFor(() => expect(screen.getByText('Communication')).toBeInTheDocument());
  expect(screen.getByText('Personal')).toBeInTheDocument();
  expect(screen.getByText('Relationship notes')).toBeInTheDocument();
  expect(screen.queryByText('Loading…')).not.toBeInTheDocument();
});

test('when the backend has never stored a preference, the default set is checked', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(null);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByLabelText('Email')).toBeInTheDocument());
  // 'emails' is in DEFAULT_ENABLED_CONTACT_FIELDS.
  expect(screen.getByLabelText('Email')).toBeChecked();
  // 'links' (URLs) is not in the default set.
  expect(screen.getByLabelText('Websites')).not.toBeChecked();
});

test('the stored enabled fields determine which switches are checked', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['links']);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByLabelText('Websites')).toBeInTheDocument());
  expect(screen.getByLabelText('Websites')).toBeChecked();
  expect(screen.getByLabelText('Email')).not.toBeChecked();
});

test('a load failure shows an error with retry and renders no switches', async () => {
  vi.mocked(getEnabledContactFields).mockRejectedValue(new UserFacingError('Backend unreachable'));

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByText('Backend unreachable')).toBeInTheDocument());
  expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  expect(screen.queryByRole('switch')).not.toBeInTheDocument();
  expect(screen.queryByText('Personal')).not.toBeInTheDocument();
  expect(updateEnabledContactFields).not.toHaveBeenCalled();
  expect(updateHideEmptyFields).not.toHaveBeenCalled();
});

test('a hide-empty load failure also shows the error with retry and renders no switches', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(getHideEmptyFields).mockRejectedValue(new UserFacingError('Could not load hide-empty'));

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByText('Could not load hide-empty')).toBeInTheDocument());
  expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  expect(screen.queryByRole('switch')).not.toBeInTheDocument();
});

test('retrying a failed load repeats both requests, renders the stored values, and allows toggling', async () => {
  vi.mocked(getEnabledContactFields)
    .mockRejectedValueOnce(new UserFacingError('Backend unreachable'))
    .mockResolvedValueOnce(['links']);
  vi.mocked(getHideEmptyFields).mockResolvedValueOnce(false).mockResolvedValueOnce(true);
  vi.mocked(updateEnabledContactFields).mockResolvedValue(['links', 'emails']);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByText('Backend unreachable')).toBeInTheDocument());
  expect(screen.queryByRole('switch')).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));

  await waitFor(() => expect(screen.getByLabelText('Websites')).toBeChecked());
  expect(screen.getByLabelText('Email')).not.toBeChecked();
  expect(screen.getByLabelText('Hide empty fields')).toBeChecked();
  expect(screen.queryByText('Backend unreachable')).not.toBeInTheDocument();
  expect(getEnabledContactFields).toHaveBeenCalledTimes(2);
  expect(getHideEmptyFields).toHaveBeenCalledTimes(2);

  fireEvent.click(screen.getByLabelText('Email'));

  expect(screen.getByLabelText('Email')).toBeChecked();
  await waitFor(() =>
    expect(updateEnabledContactFields).toHaveBeenCalledWith(
      expect.arrayContaining(['links', 'emails']),
    ),
  );
});

test('toggling a field off saves the updated set without that key', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails', 'links']);
  vi.mocked(updateEnabledContactFields).mockResolvedValue(['links']);

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Email')).toBeChecked());

  fireEvent.click(screen.getByLabelText('Email'));

  expect(screen.getByLabelText('Email')).not.toBeChecked();
  await waitFor(() =>
    expect(updateEnabledContactFields).toHaveBeenCalledWith(expect.arrayContaining(['links'])),
  );
  const savedArgs = vi.mocked(updateEnabledContactFields).mock.calls[0][0];
  expect(savedArgs).not.toContain('emails');
});

test('toggling a field on saves the updated set including that key', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateEnabledContactFields).mockResolvedValue(['emails', 'links']);

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Websites')).not.toBeChecked());

  fireEvent.click(screen.getByLabelText('Websites'));

  expect(screen.getByLabelText('Websites')).toBeChecked();
  await waitFor(() =>
    expect(updateEnabledContactFields).toHaveBeenCalledWith(
      expect.arrayContaining(['emails', 'links']),
    ),
  );
});

test('a save failure shows an error message and rolls back the optimistic toggle', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateEnabledContactFields).mockRejectedValue(new UserFacingError('Save failed hard'));

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Websites')).not.toBeChecked());

  fireEvent.click(screen.getByLabelText('Websites'));

  await waitFor(() => expect(screen.getByText('Save failed hard')).toBeInTheDocument());
  expect(screen.getByLabelText('Websites')).not.toBeChecked();
});
test('ambiguous field pairs carry one-line descriptions (issue #1775)', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByText('Communication')).toBeInTheDocument());
  expect(
    screen.getByText('A single date, such as a wedding or the first time you met.'),
  ).toBeInTheDocument();
  expect(
    screen.getByText('A list of dates you want to remember, each with its own type.'),
  ).toBeInTheDocument();
  expect(
    screen.getByText(
      'The language this contact card is written in, not a language the person speaks.',
    ),
  ).toBeInTheDocument();
  expect(screen.getByText('The languages this person speaks.')).toBeInTheDocument();
});

test('jargon labels match the form wording (issue #1775)', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByLabelText('Email')).toBeInTheDocument());
  expect(screen.getByLabelText('Kind')).toBeInTheDocument();
  expect(screen.getByLabelText('Instant messaging')).toBeInTheDocument();
  expect(screen.getByLabelText('Preferred languages')).toBeInTheDocument();
  expect(screen.queryByText('Mycorrhizal')).not.toBeInTheDocument();
});

// Issue #1997: the account-wide hide-empty default.
test('the hide-empty switch reflects the stored account default', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(getHideEmptyFields).mockResolvedValue(true);

  render(<ContactFieldSettings />);

  await waitFor(() => expect(screen.getByLabelText('Hide empty fields')).toBeChecked());
});

test('toggling hide-empty saves the account default without touching the field list', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateHideEmptyFields).mockResolvedValue(true);

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Hide empty fields')).not.toBeChecked());

  fireEvent.click(screen.getByLabelText('Hide empty fields'));

  expect(screen.getByLabelText('Hide empty fields')).toBeChecked();
  await waitFor(() => expect(updateHideEmptyFields).toHaveBeenCalledWith(true));
  expect(updateEnabledContactFields).not.toHaveBeenCalled();
});

test('a failed hide-empty save shows an error and rolls back the optimistic toggle', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateHideEmptyFields).mockRejectedValue(
    new UserFacingError('Could not save hide-empty'),
  );

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Hide empty fields')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Hide empty fields'));

  expect(screen.getByLabelText('Hide empty fields')).toBeChecked();
  await waitFor(() => expect(screen.getByText('Could not save hide-empty')).toBeInTheDocument());
  expect(screen.getByLabelText('Hide empty fields')).not.toBeChecked();
});

// Issue #2917: with the backend down, fetch rejects with a bare TypeError whose
// message ("Failed to fetch") means nothing to the user. The shared
// getErrorMessage() names the condition instead.
const NETWORK_ERROR = "Couldn't reach the server. Check your connection and try again.";

function expectNetworkError() {
  return waitFor(() => expect(screen.getByText(NETWORK_ERROR)).toBeInTheDocument());
}

function expectNoRawFetchMessage() {
  expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
}

test('a load network failure shows the localized network message', async () => {
  vi.mocked(getEnabledContactFields).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactFieldSettings />);

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a toggle-save network failure shows the localized network message', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateEnabledContactFields).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Websites')).not.toBeChecked());

  fireEvent.click(screen.getByLabelText('Websites'));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a hide-empty save network failure shows the localized network message', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateHideEmptyFields).mockRejectedValue(new TypeError('Failed to fetch'));

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Hide empty fields')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Hide empty fields'));

  await expectNetworkError();
  expectNoRawFetchMessage();
});

test('a non-Error load rejection still shows the localized fallback message', async () => {
  vi.mocked(getEnabledContactFields).mockRejectedValue('offline');

  render(<ContactFieldSettings />);

  await waitFor(() =>
    expect(screen.getByText('Unable to load contact field settings.')).toBeInTheDocument(),
  );
});

test('a non-Error toggle-save rejection still shows the localized fallback message', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateEnabledContactFields).mockRejectedValue('offline');

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Websites')).not.toBeChecked());

  fireEvent.click(screen.getByLabelText('Websites'));

  await waitFor(() =>
    expect(screen.getByText('Unable to save contact field settings.')).toBeInTheDocument(),
  );
});

test('a non-Error hide-empty-save rejection still shows the localized fallback message', async () => {
  vi.mocked(getEnabledContactFields).mockResolvedValue(['emails']);
  vi.mocked(updateHideEmptyFields).mockRejectedValue('offline');

  render(<ContactFieldSettings />);
  await waitFor(() => expect(screen.getByLabelText('Hide empty fields')).toBeInTheDocument());

  fireEvent.click(screen.getByLabelText('Hide empty fields'));

  await waitFor(() =>
    expect(screen.getByText('Unable to save contact field settings.')).toBeInTheDocument(),
  );
});
