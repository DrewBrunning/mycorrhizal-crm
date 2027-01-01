import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider, setDateFormatPreference } from '../DateFormatProvider';
import { pickDate } from '../testSupport/dateField';
import AssistantActivitySettings from './AssistantActivitySettings';

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date('2026-12-15T12:00:00Z'));
  setDateFormatPreference('eu');
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  localStorage.clear();
  vi.unstubAllGlobals();
});

type Handler = (url: string, init?: RequestInit) => { status?: number; body: unknown };

function mockFetch(handler: Handler) {
  const spy = vi.fn(async (url: string, init?: RequestInit) => {
    const { status = 200, body } = handler(url, init);
    return {
      ok: status >= 200 && status < 300,
      status,
      json: async () => body,
      text: async () => JSON.stringify(body),
    };
  });
  vi.stubGlobal('fetch', spy);
  return spy;
}

function call(overrides: Record<string, unknown> = {}) {
  return {
    id: 1,
    api_token_id: 3,
    token_name: 'Claude Desktop',
    credential_kind: 'api_token',
    tool: 'search_contacts',
    operation: 'searchAll',
    result: 'succeeded',
    reason_code: '',
    duration_ms: 18,
    request_id: 'req-1',
    params_truncated: false,
    response_truncated: false,
    created_at: '2026-12-08T10:15:00Z',
    ...overrides,
  };
}

function renderCard() {
  return render(
    <DateFormatProvider>
      <SnackbarProvider>
        <AssistantActivitySettings />
      </SnackbarProvider>
    </DateFormatProvider>,
  );
}

const listBody = (items: unknown[], next = '') => ({ items, next_cursor: next, limit: 25 });

test('lists calls with tool, credential, and a text result label', async () => {
  mockFetch(() => ({
    body: listBody([
      call(),
      call({ id: 2, result: 'refused', reason_code: 'not_served', tool: 'get_contact' }),
      call({ id: 3, credential_kind: 'session', token_name: '', tool: 'list_circles' }),
    ]),
  }));
  renderCard();

  expect(await screen.findByText('search_contacts')).toBeInTheDocument();
  expect(screen.getAllByText('Claude Desktop').length).toBeGreaterThan(0);
  expect(screen.getAllByText('Succeeded')).toHaveLength(2);
  expect(screen.getByText('Refused')).toBeInTheDocument();
  expect(screen.getByText('Web session')).toBeInTheDocument();
});

test('shows the empty state', async () => {
  mockFetch(() => ({ body: listBody([]) }));
  renderCard();
  expect(await screen.findByText('No assistant activity yet')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
});

test('shows an error when the list fails to load', async () => {
  mockFetch(() => ({ status: 500, body: {} }));
  renderCard();
  expect(await screen.findByRole('alert')).toBeInTheDocument();
});

test('load more appends the next page using the cursor and hides at the end', async () => {
  const spy = mockFetch((url) =>
    url.includes('cursor=abc')
      ? { body: listBody([call({ id: 2, tool: 'get_contact' })]) }
      : { body: listBody([call({ id: 1 })], 'abc') },
  );
  renderCard();
  await screen.findByText('search_contacts');

  fireEvent.click(screen.getByRole('button', { name: 'Load more' }));

  expect(await screen.findByText('get_contact')).toBeInTheDocument();
  expect(screen.getByText('search_contacts')).toBeInTheDocument();
  expect(spy.mock.calls.some(([u]) => String(u).includes('cursor=abc'))).toBe(true);
  expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
});

test('filters send tool, result and date range, and reset clears', async () => {
  const spy = mockFetch(() => ({ body: listBody([call()]) }));
  renderCard();
  await screen.findByText('search_contacts');

  fireEvent.change(screen.getByRole('textbox', { name: 'Tool' }), {
    target: { value: 'get_contact' },
  });
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Result' }));
  fireEvent.click(await screen.findByRole('option', { name: 'Refused' }));
  await pickDate('From', '2026-12-01');
  await pickDate('To', '2026-12-05');
  fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));

  await waitFor(() => {
    const last = String(spy.mock.calls[spy.mock.calls.length - 1][0]);
    expect(last).toContain('tool=get_contact');
    expect(last).toContain('result=refused');
    expect(last).toContain('since=2026-12-01');
    expect(last).toContain('until=2026-12-05');
  });

  fireEvent.click(screen.getByRole('button', { name: 'Reset filters' }));
  await waitFor(() => {
    const last = String(spy.mock.calls[spy.mock.calls.length - 1][0]);
    expect(last).not.toContain('tool=');
    expect(last).not.toContain('result=');
  });
});

test('filtered empty result says nothing matched', async () => {
  mockFetch((url) => ({ body: listBody(url.includes('tool=x') ? [] : [call()]) }));
  renderCard();
  await screen.findByText('search_contacts');
  fireEvent.change(screen.getByRole('textbox', { name: 'Tool' }), { target: { value: 'x' } });
  fireEvent.click(screen.getByRole('button', { name: 'Apply filters' }));
  expect(await screen.findByText('No calls match these filters')).toBeInTheDocument();
});

test('detail dialog shows masked params and response as text with truncation badges', async () => {
  mockFetch((url) =>
    url.endsWith('/mcp-calls/1')
      ? {
          body: {
            ...call({ params_truncated: true, response_truncated: true, request_id: 'req-1' }),
            params: { query: '<img src=x onerror=alert(1)>', limit: 5 },
            response: { counts: { contacts: 2 } },
          },
        }
      : { body: listBody([call()]) },
  );
  renderCard();
  await screen.findByText('search_contacts');

  const trigger = screen.getByRole('button', { name: /View details for search_contacts/ });
  trigger.focus();
  fireEvent.click(trigger);

  const dialog = await screen.findByRole('dialog', { name: 'Assistant call details' });
  expect(within(dialog).getByText('Parameters truncated')).toBeInTheDocument();
  expect(within(dialog).getByText('Response truncated')).toBeInTheDocument();
  expect(within(dialog).getByText('req-1')).toBeInTheDocument();
  // Rendered as inert text, never as markup.
  expect(dialog.querySelector('img')).toBeNull();
  expect(dialog.textContent).toContain('<img src=x onerror=alert(1)>');
  expect(dialog.textContent).toContain('"contacts": 2');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  await waitFor(() => expect(trigger).toHaveFocus());
});

test('detail omits truncation badges when nothing was truncated', async () => {
  mockFetch((url) =>
    url.endsWith('/mcp-calls/1')
      ? { body: { ...call(), params: {}, response: {} } }
      : { body: listBody([call()]) },
  );
  renderCard();
  await screen.findByText('search_contacts');
  fireEvent.click(screen.getByRole('button', { name: /View details for search_contacts/ }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).queryByText('Parameters truncated')).not.toBeInTheDocument();
  expect(within(dialog).getAllByText('Nothing recorded')).toHaveLength(2);
});

test('another account call (404) shows an error in the dialog, not details', async () => {
  mockFetch((url) =>
    url.endsWith('/mcp-calls/1')
      ? { status: 404, body: { error: 'not found' } }
      : { body: listBody([call()]) },
  );
  renderCard();
  await screen.findByText('search_contacts');
  fireEvent.click(screen.getByRole('button', { name: /View details for search_contacts/ }));
  const dialog = await screen.findByRole('dialog');
  expect(await within(dialog).findByRole('alert')).toBeInTheDocument();
  expect(within(dialog).queryByText('Parameters')).not.toBeInTheDocument();
});

test.each([
  ['invalid_arguments', 'The tool arguments were not valid'],
  ['unknown_tool', 'The tool does not exist'],
  ['not_served', 'The tool is not available to this credential'],
  ['not_found', 'The item was not found'],
  ['tool_error', 'The tool reported an error'],
  ['internal_error', 'The server hit an internal error'],
  ['cancelled', 'The client cancelled the call'],
  ['deadline_exceeded', 'The call took too long'],
  ['auth_token_scope_required', 'This token can only read; it needs write access'],
  ['validation_request_failed', 'The request was not valid'],
  ['common_precondition_failed', 'The item changed since it was read; read it again and try again'],
  ['contact_uid_immutable', 'The identifier of a contact cannot be changed'],
  ['note_requires_content_or_image', 'A note needs text or at least one image'],
  ['activity_end_before_start', 'The end date cannot be before the start date'],
  ['account_resource_quota_reached', 'The account has reached its limit for this item'],
  ['common_idempotency_key_too_long', 'The retry key is too long'],
  ['common_idempotency_key_reused', 'The retry key was already used for a different request'],
  ['common_request_in_progress', 'A request with this retry key is still in progress'],
  [
    'common_request_result_unavailable',
    'An earlier request with this retry key completed, but its result is unavailable; do not retry it',
  ],
  ['common_request_body_unreadable', 'The request could not be read'],
])('reason code %s maps to translated text', async (code, text) => {
  mockFetch(() => ({ body: listBody([call({ result: 'error', reason_code: code })]) }));
  renderCard();
  expect(await screen.findByText(text)).toBeInTheDocument();
});

test('an unknown reason code falls back to showing the raw code', async () => {
  mockFetch(() => ({ body: listBody([call({ result: 'error', reason_code: 'brand_new_code' })]) }));
  renderCard();
  expect(await screen.findByText('Reason code: brand_new_code')).toBeInTheDocument();
});

test.each([
  ['refused', 'Refused'],
  ['invalid', 'Invalid'],
  ['error', 'Error'],
  ['interrupted', 'Interrupted'],
])('result %s has a text label', async (result, label) => {
  mockFetch(() => ({ body: listBody([call({ result })]) }));
  renderCard();
  expect(await screen.findByText(label, { selector: '.MuiChip-label' })).toBeInTheDocument();
});

test('list shows credential name fallback and truncation flags', async () => {
  mockFetch(() => ({
    body: listBody([
      call({ token_name: '', credential_kind: 'api_token', params_truncated: true }),
    ]),
  }));
  renderCard();
  expect(await screen.findByText('Deleted token')).toBeInTheDocument();
});

test('announces how many calls are showing', async () => {
  mockFetch(() => ({ body: listBody([call(), call({ id: 2 })]) }));
  renderCard();
  await screen.findAllByText('search_contacts');
  expect(screen.getByRole('status')).toHaveTextContent('Showing 2 calls');
});
