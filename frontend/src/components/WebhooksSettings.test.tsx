import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import {
  createWebhook,
  deleteWebhook,
  getWebhookDeliveries,
  getWebhooks,
  testWebhook,
  updateWebhook,
  type Webhook,
  type WebhookCreateResponse,
} from '../api/webhooks';
import { SnackbarProvider } from '../context/SnackbarContext';
import { focusAndClick, installClipboard, restoreClipboard } from '../testSupport/clipboard';
import { attemptDismiss, DISMISSALS, deferred } from '../testSupport/dialogDismiss';
import { UserFacingError } from '../utils/userFacingError';
import WebhooksSettings from './WebhooksSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  restoreClipboard();
});

vi.mock('../api/webhooks', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/webhooks')>();
  return {
    ...actual,
    getWebhooks: vi.fn(),
    createWebhook: vi.fn(),
    updateWebhook: vi.fn(),
    deleteWebhook: vi.fn(),
    testWebhook: vi.fn(),
    getWebhookDeliveries: vi.fn(),
  };
});

function renderSettings() {
  return render(
    <SnackbarProvider>
      <WebhooksSettings />
    </SnackbarProvider>,
  );
}

function webhook(overrides: Partial<Webhook> = {}): Webhook {
  return {
    id: 1,
    name: 'My webhook',
    url: 'https://example.com/hook',
    events: ['contact.created'],
    is_active: true,
    include_sensitive: null,
    created_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

beforeEach(() => {
  vi.mocked(getWebhooks).mockReset();
  vi.mocked(createWebhook).mockReset();
  vi.mocked(updateWebhook).mockReset();
  vi.mocked(deleteWebhook).mockReset();
  vi.mocked(testWebhook).mockReset();
  vi.mocked(getWebhookDeliveries).mockReset();
});

test('shows the empty state when no webhooks are configured', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());
});

test('lists a webhook with its active status and event count', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([
    webhook({
      name: 'Inactive hook',
      is_active: false,
      events: ['contact.created', 'note.created'],
    }),
  ]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('Inactive hook')).toBeInTheDocument());
  expect(screen.getByText('Inactive')).toBeInTheDocument();
  expect(screen.getByText('2 events')).toBeInTheDocument();
  expect(screen.getByText(/use the server default/i)).toBeInTheDocument();
});

test('the default notice is absent when every webhook made an explicit choice', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ include_sensitive: true })]);
  renderSettings();

  await waitFor(() => expect(screen.getByText('My webhook')).toBeInTheDocument());
  expect(screen.queryByText(/use the server default/i)).not.toBeInTheDocument();
});

test('creating a webhook posts the form and reveals the secret exactly once', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  const created = {
    ...webhook({
      id: 9,
      name: 'New Hook',
      url: 'https://example.com/new',
      events: ['contact.created'],
    }),
    secret: 'whsec_abc123',
  };
  vi.mocked(createWebhook).mockResolvedValue(created);

  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'New Hook' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/new' },
  });

  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));

  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createWebhook).toHaveBeenCalledWith(
      expect.objectContaining({
        name: 'New Hook',
        url: 'https://example.com/new',
        events: ['contact.created'],
        include_sensitive: null,
      }),
    ),
  );

  // The secret is shown once, right after creation.
  await waitFor(() => expect(screen.getByText('Webhook secret')).toBeInTheDocument());
  expect(screen.getByDisplayValue('whsec_abc123')).toBeInTheDocument();
});

test('creating a webhook can omit private and secret data', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  vi.mocked(createWebhook).mockResolvedValue({
    ...webhook({ id: 10, name: 'Filtered', include_sensitive: false }),
    secret: 'whsec_filtered',
  });

  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'Filtered' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/filtered' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
  fireEvent.click(screen.getByLabelText('Include private and secret data'));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(createWebhook).toHaveBeenCalledWith(
      expect.objectContaining({
        include_sensitive: false,
      }),
    ),
  );
});

test('editing a webhook that uses the default explains the v2 change', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 5, include_sensitive: null })]);
  vi.mocked(updateWebhook).mockResolvedValue(webhook({ id: 5, include_sensitive: false }));

  renderSettings();
  await waitFor(() => expect(screen.getByText('My webhook')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  expect(screen.getByText(/follows the server default/i)).toBeInTheDocument();

  fireEvent.click(screen.getByLabelText('Include private and secret data'));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateWebhook).toHaveBeenCalledWith(
      5,
      expect.objectContaining({ include_sensitive: false }),
    ),
  );
});

test('pinning full data from the server default sends an explicit true', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 6, include_sensitive: null })]);
  vi.mocked(updateWebhook).mockResolvedValue(webhook({ id: 6, include_sensitive: true }));

  renderSettings();
  await waitFor(() => expect(screen.getByText('My webhook')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  fireEvent.click(screen.getByRole('button', { name: /keep full data/i }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateWebhook).toHaveBeenCalledWith(
      6,
      expect.objectContaining({ include_sensitive: true }),
    ),
  );
});

test('editing a webhook prefills the form and saves via update', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 4, name: 'Original' })]);
  vi.mocked(updateWebhook).mockResolvedValue(webhook({ id: 4, name: 'Renamed' }));

  renderSettings();
  await waitFor(() => expect(screen.getByText('Original')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  const nameInput = screen.getByLabelText('Name *') as HTMLInputElement;
  expect(nameInput.value).toBe('Original');

  fireEvent.change(nameInput, { target: { value: 'Renamed' } });
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  await waitFor(() =>
    expect(updateWebhook).toHaveBeenCalledWith(4, expect.objectContaining({ name: 'Renamed' })),
  );
});

test('deleting a webhook requires confirmation', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 6, name: 'To Delete' })]);
  vi.mocked(deleteWebhook).mockResolvedValue(undefined);

  renderSettings();
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  expect(deleteWebhook).not.toHaveBeenCalled();
  expect(screen.getByText(/delete/i, { selector: 'h2' })).toBeInTheDocument();

  fireEvent.click(screen.getAllByRole('button', { name: /delete/i }).slice(-1)[0]);

  await waitFor(() => expect(deleteWebhook).toHaveBeenCalledWith(6));
  await waitFor(() => expect(screen.queryByText('To Delete')).not.toBeInTheDocument());
});

test('testing a webhook reports a successful delivery', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 2, name: 'Live Hook' })]);
  vi.mocked(testWebhook).mockResolvedValue({
    delivery: {
      id: 1,
      event_type: 'contact.created',
      status_code: 200,
      error: null,
      attempts: 1,
      created_at: '2026-01-01T00:00:00Z',
    },
  });

  renderSettings();
  await waitFor(() => expect(screen.getByText('Live Hook')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Test\b/ }));

  await waitFor(() => expect(screen.getByText('Test delivered (200)')).toBeInTheDocument());
});

test('testing a webhook reports a failed delivery without throwing', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 3, name: 'Flaky Hook' })]);
  vi.mocked(testWebhook).mockResolvedValue({
    delivery: {
      id: 2,
      event_type: 'contact.created',
      status_code: 500,
      error: 'connection refused',
      attempts: 1,
      created_at: '2026-01-01T00:00:00Z',
    },
  });

  renderSettings();
  await waitFor(() => expect(screen.getByText('Flaky Hook')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Test\b/ }));

  await waitFor(() =>
    expect(screen.getByText(/test failed: connection refused/i)).toBeInTheDocument(),
  );
});

test.each([
  [502, 'Test failed: the webhook URL answered with status 502'],
  [null, 'Test failed: the webhook URL did not answer'],
])(
  'a failed delivery with no error text is worded in the UI language (status %s, #2920)',
  async (statusCode, expected) => {
    // Was the hardcoded English `status ${code ?? 'unknown'}`.
    vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 4, name: 'Silent Hook' })]);
    vi.mocked(testWebhook).mockResolvedValue({
      delivery: {
        id: 3,
        event_type: 'contact.created',
        status_code: statusCode,
        error: null,
        attempts: 1,
        created_at: '2026-01-01T00:00:00Z',
      },
    });

    renderSettings();
    await waitFor(() => expect(screen.getByText('Silent Hook')).toBeInTheDocument());
    fireEvent.click(screen.getByRole('button', { name: /^Test\b/ }));

    await waitFor(() => expect(screen.getByText(expected)).toBeInTheDocument());
  },
);

test('a delivery with no status code shows a translated Error chip, not "err" (#2920)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 9, name: 'Unreachable Hook' })]);
  vi.mocked(getWebhookDeliveries).mockResolvedValue([
    {
      id: 1,
      event_type: 'contact.updated',
      status_code: null,
      error: 'dial tcp: connection refused',
      attempts: 1,
      created_at: '2026-01-01T00:00:00Z',
    },
  ]);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Unreachable Hook')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /recent deliveries/i }));

  await waitFor(() => expect(screen.getByText('contact.updated')).toBeInTheDocument());
  expect(screen.getByText('Error')).toBeInTheDocument();
  expect(screen.queryByText('err')).not.toBeInTheDocument();
});

test('expanding deliveries fetches them once and shows recent attempts', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 8, name: 'Hook With History' })]);
  vi.mocked(getWebhookDeliveries).mockResolvedValue([
    {
      id: 1,
      event_type: 'contact.created',
      status_code: 200,
      error: null,
      attempts: 1,
      created_at: '2026-01-01T00:00:00Z',
    },
  ]);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Hook With History')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /recent deliveries/i }));

  await waitFor(() => expect(getWebhookDeliveries).toHaveBeenCalledWith(8));
  await waitFor(() => expect(screen.getByText('contact.created')).toBeInTheDocument());

  // Collapsing and re-expanding does not refetch.
  fireEvent.click(screen.getByRole('button', { name: /recent deliveries/i }));
  fireEvent.click(screen.getByRole('button', { name: /recent deliveries/i }));
  expect(getWebhookDeliveries).toHaveBeenCalledTimes(1);
});

test('shows a "will not retry" badge for a webhook whose deliveries fail permanently (INT-04)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([
    webhook({
      id: 3,
      name: 'Dead Receiver',
      delivery_health: {
        last_delivery_at: '2026-02-01T00:00:00Z',
        last_status_code: 404,
        last_error: 'unexpected status 404',
        failed_permanently: true,
        terminal_reason: 'remote-resource-deleted',
        retrying: false,
      },
    }),
  ]);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Dead Receiver')).toBeInTheDocument());
  expect(screen.getByText('Will not retry')).toBeInTheDocument();
});

test('marks an individual permanently-failed delivery row', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 9, name: 'Hook' })]);
  vi.mocked(getWebhookDeliveries).mockResolvedValue([
    {
      id: 1,
      event_type: 'contact.created',
      status_code: 401,
      error: 'unexpected status 401',
      attempts: 1,
      created_at: '2026-01-01T00:00:00Z',
      failed_permanently: true,
      terminal_reason: 'auth-expiry',
    },
  ]);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Hook')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /recent deliveries/i }));

  await waitFor(() => expect(screen.getByText('contact.created')).toBeInTheDocument());
  expect(screen.getByText('Will not retry')).toBeInTheDocument();
});

// #2920: a failed save or delete is worded by getErrorMessageOr, so a network
// failure names the condition rather than the raw "Failed to fetch".
const networkError = "Couldn't reach the server. Check your connection and try again.";

test('a failed save shows the translated network error (#2920)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  vi.mocked(createWebhook).mockRejectedValue(new TypeError('Failed to fetch'));
  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'New Hook' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/n' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  expect(await screen.findByText(networkError)).toBeInTheDocument();
  expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
});

test('a failed delete shows the translated network error (#2920)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 6, name: 'To Delete' })]);
  vi.mocked(deleteWebhook).mockRejectedValue(new TypeError('Failed to fetch'));
  renderSettings();
  await waitFor(() => expect(screen.getByText('To Delete')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  fireEvent.click(screen.getAllByRole('button', { name: /delete/i }).slice(-1)[0]);

  expect(await screen.findByText(networkError)).toBeInTheDocument();
  expect(screen.getByText('To Delete')).toBeInTheDocument();
});

// Issue #4122: save errors in the add/edit dialog must render inside the open
// modal, not only on the page-level alert hidden behind it.
test('an add save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  vi.mocked(createWebhook).mockRejectedValue(new UserFacingError('webhook save exploded'));

  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'Broken Hook' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/broken' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('webhook save exploded');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect((screen.getByLabelText('Name *') as HTMLInputElement).value).toBe('Broken Hook');
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('an edit save failure renders the error inside the dialog and keeps it open (#4122)', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 4, name: 'Original' })]);
  vi.mocked(updateWebhook).mockRejectedValue(new UserFacingError('webhook update failed'));

  renderSettings();
  await waitFor(() => expect(screen.getByText('Original')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  const dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('webhook update failed');
  expect(screen.getByRole('dialog')).toBeInTheDocument();
  expect(screen.getAllByRole('alert')).toHaveLength(1);
});

test('the dialog save error is cleared when closing, reopening, and saving again (#4122)', async () => {
  const secondSave = deferred<WebhookCreateResponse>();
  vi.mocked(getWebhooks).mockResolvedValue([]);
  vi.mocked(createWebhook)
    .mockRejectedValueOnce(new UserFacingError('first failure'))
    .mockReturnValueOnce(secondSave.promise);

  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'Broken Hook' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/broken' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));

  let dialog = screen.getByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('first failure');

  fireEvent.click(within(dialog).getByRole('button', { name: /^save$/i }));
  await waitFor(() => expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument());

  // The dialog stays open until the save settles (#4439).
  await act(async () => secondSave.reject(new UserFacingError('second failure')));
  expect(within(dialog).getByRole('alert')).toHaveTextContent('second failure');

  fireEvent.click(within(dialog).getByRole('button', { name: /cancel/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  dialog = screen.getByRole('dialog');
  expect(within(dialog).queryByRole('alert')).not.toBeInTheDocument();
});

// Issue #4439: a save in flight owns the dialog. Closing it then would hide
// the inline error and throw away what the user typed.
async function startAdd() {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  renderSettings();
  await waitFor(() => expect(screen.getByText('No webhooks configured yet.')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'Typed name' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/x/' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
}

function clickSave() {
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
}

test.each(DISMISSALS)(
  '%s cannot close the add dialog while saving, and a failure shows inline (#4439)',
  async (how) => {
    const save = deferred<WebhookCreateResponse>();
    vi.mocked(createWebhook).mockReturnValue(save.promise);
    await startAdd();
    clickSave();
    expect(createWebhook).toHaveBeenCalledTimes(1);

    attemptDismiss(how);
    expect(screen.queryByRole('dialog')).toBeInTheDocument();

    await act(async () => save.reject(new UserFacingError('server said no')));
    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByRole('alert')).toHaveTextContent('server said no');
    expect(within(dialog).getByLabelText('Name *')).toHaveValue('Typed name');
    expect(within(dialog).getByLabelText('URL *')).toHaveValue('https://example.com/x/');
  },
);

test('Cancel is disabled only while saving, and works again after a failure (#4439)', async () => {
  const save = deferred<WebhookCreateResponse>();
  vi.mocked(createWebhook).mockReturnValue(save.promise);
  await startAdd();
  const cancel = screen.getByRole('button', { name: 'Cancel' });
  expect(cancel).toBeEnabled();
  clickSave();
  expect(cancel).toBeDisabled();

  await act(async () => save.reject(new UserFacingError('server said no')));
  expect(cancel).toBeEnabled();
  attemptDismiss('Cancel');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

test('Escape cannot close the edit dialog while saving; success closes it (#4439)', async () => {
  const save = deferred<Webhook>();
  vi.mocked(getWebhooks).mockResolvedValue([webhook({ id: 7, name: 'Original' })]);
  vi.mocked(updateWebhook).mockReturnValue(save.promise);
  renderSettings();
  await waitFor(() => expect(screen.getByText('Original')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  clickSave();

  attemptDismiss('Escape');
  expect(screen.queryByRole('dialog')).toBeInTheDocument();

  await act(async () => save.resolve(webhook({ id: 7, name: 'Renamed' })));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.getByText('Renamed')).toBeInTheDocument();
});

test('Escape still closes the dialog when nothing is saving (#4439)', async () => {
  await startAdd();
  attemptDismiss('Escape');
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

async function createAndRevealSecret() {
  vi.mocked(getWebhooks).mockResolvedValue([]);
  vi.mocked(createWebhook).mockResolvedValue({
    ...webhook({ id: 9 }),
    secret: 'whsec_abc123',
  });
  renderSettings();
  await screen.findByText('No webhooks configured yet.');
  fireEvent.click(screen.getByRole('button', { name: /add webhook/i }));
  fireEvent.change(screen.getByLabelText('Name *'), {
    target: { value: 'New Hook' },
  });
  fireEvent.change(screen.getByLabelText('URL *'), {
    target: { value: 'https://example.com/new' },
  });
  fireEvent.mouseDown(screen.getByLabelText(/events \*/i));
  fireEvent.click(await screen.findByRole('option', { name: 'Contact created' }));
  fireEvent.click(screen.getByRole('button', { name: /^save$/i }));
  await screen.findByDisplayValue('whsec_abc123');
}

// --- copy feedback (issue #4436) --------------------------------------------

test.each(['working', 'unavailable', 'denied'] as const)(
  'webhook secrets are copied and confirmed when the clipboard is %s',
  async (mode) => {
    const copied = installClipboard(mode);
    await createAndRevealSecret();
    focusAndClick(await screen.findByRole('button', { name: 'Copy' }));

    expect(await screen.findByRole('button', { name: 'Copied!' })).toBeInTheDocument();
    expect(copied).toEqual(['whsec_abc123']);
    expect(screen.queryByText("Couldn't copy to clipboard")).not.toBeInTheDocument();
  },
);

test('webhook secrets that cannot be copied show an error, never "Copied!"', async () => {
  const copied = installClipboard('broken');
  await createAndRevealSecret();
  focusAndClick(await screen.findByRole('button', { name: 'Copy' }));

  expect(await screen.findByText("Couldn't copy to clipboard")).toBeInTheDocument();
  expect(screen.queryByText('Copied!')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copied!' })).not.toBeInTheDocument();
  expect(copied).toEqual([]);
});

test('a failed test delivery returns focus to its button', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook()]);
  const request = deferred<never>();
  vi.mocked(testWebhook).mockReturnValue(request.promise);
  renderSettings();
  const button = await screen.findByRole('button', { name: /^Test\b.*My webhook/ });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});

test('a failed delete returns focus to the confirm button', async () => {
  vi.mocked(getWebhooks).mockResolvedValue([webhook()]);
  const request = deferred<never>();
  vi.mocked(deleteWebhook).mockReturnValue(request.promise);
  renderSettings();
  fireEvent.click(await screen.findByRole('button', { name: /^Delete\b/ }));
  const confirm = within(await screen.findByRole('dialog')).getByRole('button', {
    name: 'Delete',
  });

  await pressAndLoseFocus(confirm);
  request.reject(new Error('nope'));

  await waitFor(() => expect(confirm).toHaveFocus());
});
