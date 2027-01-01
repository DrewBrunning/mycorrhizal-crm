import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { ApiError } from '../api/client';
import type { Contact } from '../api/contacts';
import {
  type ApplyHouseholdAddressMember,
  type ApplyHouseholdAddressResponse,
  applyHouseholdAddress,
  type Household,
  type HouseholdApplyMode,
  type HouseholdApplyOutcome,
} from '../api/households';
import HouseholdApplyAddressDialog from './HouseholdApplyAddressDialog';

afterEach(() => {
  cleanup();
  vi.resetAllMocks();
});

vi.mock('../api/households', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/households')>();
  return { ...actual, applyHouseholdAddress: vi.fn() };
});

const applyMock = vi.mocked(applyHouseholdAddress);

const household: Household = {
  id: 'h1',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
  name: 'Smith Family',
  type: 'family_unit',
};

const contactsByUid = new Map<string, Contact>([
  ['alice-uid', { ID: 1, uid: 'alice-uid', firstname: 'Alice', lastname: 'Anderson' }],
  ['blank-uid', { ID: 2, uid: 'blank-uid', firstname: '', lastname: '' }],
]);

function row(
  uid: string,
  outcome: HouseholdApplyOutcome,
  extra: Partial<ApplyHouseholdAddressMember> = {},
): ApplyHouseholdAddressMember {
  return { member_vcard_uid: uid, outcome, revision: 'rev', ...extra };
}

function response(
  members: ApplyHouseholdAddressMember[] = [row('alice-uid', 'added')],
  overrides: Partial<ApplyHouseholdAddressResponse> = {},
): ApplyHouseholdAddressResponse {
  return {
    dry_run: true,
    mode: 'fill_empty',
    sensitive_source: { triggered: false, member_vcard_uids: [] },
    members,
    ...overrides,
  };
}

function deferred() {
  let resolve!: (value: ApplyHouseholdAddressResponse) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<ApplyHouseholdAddressResponse>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function sensitiveError() {
  return new ApiError(
    'server text',
    'CONFLICT',
    409,
    undefined,
    'req-1',
    'household_address_sensitive_source',
  );
}

const SENSITIVE_MESSAGE =
  'Applying this household address would replace or copy a private or secret address';
const FILL = 'Fill empty home addresses';
const REPLACE = 'Replace home addresses';

function renderDialog(onClose = vi.fn(), onApplied = vi.fn()) {
  render(
    <HouseholdApplyAddressDialog
      open
      household={household}
      contactsByUid={contactsByUid}
      onClose={onClose}
      onApplied={onApplied}
    />,
  );
  return { dialog: screen.getByRole('dialog'), onClose, onApplied };
}

const applyButton = () => screen.getByRole('button', { name: 'Apply' });

test('a sensitive-source refusal on apply re-previews the current mode and asks again', async () => {
  const sensitive = response([row('alice-uid', 'replaced', { revision: 'rev-sensitive' })], {
    mode: 'replace_home',
    sensitive_source: { triggered: true, member_vcard_uids: ['alice-uid'] },
  });
  applyMock
    .mockResolvedValueOnce(response())
    .mockResolvedValueOnce(response([row('alice-uid', 'replaced')], { mode: 'replace_home' }))
    .mockRejectedValueOnce(sensitiveError())
    .mockResolvedValueOnce(sensitive)
    .mockResolvedValueOnce(response([row('alice-uid', 'replaced')], { dry_run: false }));
  const { onApplied } = renderDialog();
  await screen.findByText('Will add');
  fireEvent.click(screen.getByRole('radio', { name: REPLACE }));
  await screen.findByText('Will replace');

  fireEvent.click(applyButton());

  const checkbox = await screen.findByRole('checkbox');
  expect(checkbox).not.toBeChecked();
  expect(screen.getByText(SENSITIVE_MESSAGE)).toBeInTheDocument();
  expect(applyMock).toHaveBeenNthCalledWith(4, 'h1', {
    mode: 'replace_home',
    dry_run: true,
  });
  expect(screen.getByRole('radio', { name: REPLACE })).toBeChecked();
  expect(applyButton()).toBeDisabled();
  expect(onApplied).not.toHaveBeenCalled();

  fireEvent.click(checkbox);
  fireEvent.click(applyButton());
  await screen.findByRole('button', { name: 'Close' });
  expect(applyMock).toHaveBeenNthCalledWith(5, 'h1', {
    mode: 'replace_home',
    dry_run: false,
    acknowledge_sensitive: true,
    member_revisions: { 'alice-uid': 'rev-sensitive' },
  });
});

test('confirming sends the preview revisions map and the preview sends none', async () => {
  applyMock
    .mockResolvedValueOnce(
      response([
        row('alice-uid', 'added', { revision: 'rev-alice' }),
        row('blank-uid', 'added', { revision: 'rev-blank' }),
      ]),
    )
    .mockResolvedValueOnce(
      response([row('alice-uid', 'added', { revision: 'rev-alice-write' })], {
        dry_run: false,
      }),
    );
  renderDialog();
  expect(await screen.findAllByText('Will add')).toHaveLength(2);
  expect(applyMock).toHaveBeenNthCalledWith(1, 'h1', {
    mode: 'fill_empty',
    dry_run: true,
  });

  fireEvent.click(applyButton());
  await screen.findByRole('button', { name: 'Close' });

  expect(applyMock).toHaveBeenNthCalledWith(2, 'h1', {
    mode: 'fill_empty',
    dry_run: false,
    member_revisions: { 'alice-uid': 'rev-alice', 'blank-uid': 'rev-blank' },
  });
});

test('confirming after a mode change sends the second preview revisions', async () => {
  applyMock
    .mockResolvedValueOnce(response([row('alice-uid', 'added', { revision: 'rev-fill' })]))
    .mockResolvedValueOnce(
      response([row('alice-uid', 'replaced', { revision: 'rev-replace' })], {
        mode: 'replace_home',
      }),
    )
    .mockResolvedValueOnce(
      response([row('alice-uid', 'replaced', { revision: 'rev-after' })], {
        mode: 'replace_home',
        dry_run: false,
      }),
    );
  renderDialog();
  await screen.findByText('Will add');
  fireEvent.click(screen.getByRole('radio', { name: REPLACE }));
  await screen.findByText('Will replace');

  fireEvent.click(applyButton());
  await screen.findByRole('button', { name: 'Close' });

  expect(applyMock).toHaveBeenNthCalledWith(3, 'h1', {
    mode: 'replace_home',
    dry_run: false,
    member_revisions: { 'alice-uid': 'rev-replace' },
  });
});

test('any other apply error keeps the preview and allows a retry', async () => {
  applyMock
    .mockResolvedValueOnce(response())
    .mockRejectedValueOnce(new Error('boom'))
    .mockResolvedValueOnce(response([row('alice-uid', 'added')], { dry_run: false }));
  renderDialog();
  await screen.findByText('Will add');

  fireEvent.click(applyButton());

  expect(await screen.findByRole('alert')).toHaveTextContent(
    'Something went wrong. Please try again.',
  );
  expect(screen.getByText('Will add')).toBeInTheDocument();
  expect(applyMock).toHaveBeenCalledTimes(2);
  fireEvent.click(applyButton());
  expect(await screen.findByText('Added')).toBeInTheDocument();
});

test('the radios, Cancel and Escape stay usable while a preview is pending', async () => {
  applyMock.mockReturnValue(deferred().promise);
  const { dialog, onClose } = renderDialog();
  await waitFor(() => expect(applyMock).toHaveBeenCalled());

  expect(screen.getByRole('radio', { name: REPLACE })).toBeEnabled();
  expect(applyButton()).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(onClose).toHaveBeenCalledTimes(1);
  fireEvent.keyDown(dialog, { key: 'Escape' });
  expect(onClose).toHaveBeenCalledTimes(2);
});

test('the radios, Cancel and Escape are blocked while applying', async () => {
  applyMock.mockResolvedValueOnce(response()).mockReturnValueOnce(deferred().promise);
  const { dialog, onClose } = renderDialog();
  await screen.findByText('Will add');
  fireEvent.click(applyButton());

  expect(screen.getByRole('radio', { name: REPLACE })).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Cancel' })).toBeDisabled();
  fireEvent.keyDown(dialog, { key: 'Escape' });
  expect(onClose).not.toHaveBeenCalled();
});

test('switching modes quickly shows only the last selected mode', async () => {
  const pending: Record<HouseholdApplyMode, ReturnType<typeof deferred>[]> = {
    fill_empty: [],
    replace_home: [],
  };
  applyMock.mockImplementation((_id, input) => {
    const next = deferred();
    pending[input.mode ?? 'fill_empty'].push(next);
    return next.promise;
  });
  renderDialog();
  await waitFor(() => expect(applyMock).toHaveBeenCalledTimes(1));

  fireEvent.click(screen.getByRole('radio', { name: REPLACE }));
  fireEvent.click(screen.getByRole('radio', { name: FILL }));
  expect(applyMock).toHaveBeenCalledTimes(3);

  pending.fill_empty[1].resolve(response([row('alice-uid', 'added')]));
  await screen.findByText('Will add');
  pending.replace_home[0].resolve(response([row('alice-uid', 'replaced')]));
  pending.fill_empty[0].reject(new Error('late failure'));
  await Promise.allSettled([pending.replace_home[0].promise, pending.fill_empty[0].promise]);

  expect(screen.getByText('Will add')).toBeInTheDocument();
  expect(screen.queryByText('Will replace')).toBeNull();
  expect(screen.queryByRole('alert')).toBeNull();
  expect(screen.getByRole('radio', { name: FILL })).toBeChecked();
});

test('a live region mounted for the whole dialog announces progress', async () => {
  const preview = deferred();
  const applying = deferred();
  applyMock.mockReturnValueOnce(preview.promise).mockReturnValueOnce(applying.promise);
  const { dialog } = renderDialog();
  const status = within(dialog).getByRole('status');
  await waitFor(() => expect(status).toHaveTextContent('Loading'));

  preview.resolve(response());
  await waitFor(() => expect(status).toHaveTextContent('Preview ready'));
  fireEvent.click(applyButton());
  expect(status).toHaveTextContent('Applying');
  applying.resolve(response([row('alice-uid', 'added')], { dry_run: false }));
  await waitFor(() => expect(status).toHaveTextContent('Finished applying'));

  expect(within(dialog).getByRole('status')).toBe(status);
  expect(dialog.querySelector('ul')).not.toHaveAttribute('aria-live');
});

test('a household with no members says so, visibly and to screen readers', async () => {
  applyMock.mockResolvedValue(response([]));
  const { dialog } = renderDialog();

  expect(await within(dialog).findAllByText('No members yet')).not.toHaveLength(0);
  expect(within(dialog).getByRole('status')).toHaveTextContent('No members yet');
  expect(dialog.querySelector('ul')).toBeNull();
  expect(applyButton()).toBeDisabled();
});

test('a failed preview shows the error and keeps Apply disabled', async () => {
  applyMock.mockRejectedValue(new Error('boom'));
  const { dialog } = renderDialog();

  expect(await screen.findByRole('alert')).toHaveTextContent(
    'Something went wrong. Please try again.',
  );
  expect(applyButton()).toBeDisabled();
  expect(within(dialog).getByRole('status')).toBeEmptyDOMElement();
});

test('rows fall back to the UID, localize reason codes and show unknown tokens raw', async () => {
  applyMock.mockResolvedValue(
    response([
      row('stranger-uid', 'unchanged'),
      row('blank-uid', 'skipped_has_home'),
      row('r1', 'skipped_stale', { reason_code: 'household_address_missing' }),
      row('r2', 'skipped_not_current', { reason_code: 'not_a_known_reason' }),
      row('r3', 'skipped_pet'),
      row('r4', 'failed'),
      row('r5', 'brand_new_outcome' as HouseholdApplyOutcome),
    ]),
  );
  renderDialog();

  expect(await screen.findByText('stranger-uid')).toBeInTheDocument();
  for (const text of [
    'blank-uid',
    'Already has this address',
    'Has a home address (skipped)',
    'Contact changed (skipped)',
    'The household has no address to apply',
    'Not a current member (skipped)',
    'not_a_known_reason',
    'Pet (skipped)',
    'Failed',
    'brand_new_outcome',
  ]) {
    expect(screen.getByText(text)).toBeInTheDocument();
  }
});

test('renders nothing and calls nothing without a household', () => {
  render(
    <HouseholdApplyAddressDialog
      open={false}
      household={null}
      contactsByUid={contactsByUid}
      onClose={vi.fn()}
      onApplied={vi.fn()}
    />,
  );
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(applyMock).not.toHaveBeenCalled();
});

// #4453: Apply is replaced by Close, which unmounted the focused control.
test('a successful apply moves focus to Close', async () => {
  applyMock
    .mockResolvedValueOnce(response())
    .mockResolvedValueOnce(response([row('alice-uid', 'added')], { dry_run: false }));
  renderDialog();
  await screen.findByText('Will add');
  applyButton().focus();

  fireEvent.click(applyButton());

  const close = await screen.findByRole('button', { name: 'Close' });
  await waitFor(() => expect(close).toHaveFocus());
});

// Apply is disabled while the request runs, so the dialog's focus trap may take
// focus meanwhile: the contract is only that it never leaves the dialog.
test('a failed apply keeps focus in the dialog and Apply in place', async () => {
  applyMock.mockResolvedValueOnce(response()).mockRejectedValueOnce(new Error('boom'));
  renderDialog();
  await screen.findByText('Will add');
  applyButton().focus();

  fireEvent.click(applyButton());

  await screen.findByRole('alert');
  expect(applyButton()).toBeEnabled();
  expect(screen.queryByRole('button', { name: 'Close' })).not.toBeInTheDocument();
  await waitFor(() => expect(document.activeElement?.closest('.MuiDialog-root')).not.toBeNull());
});
