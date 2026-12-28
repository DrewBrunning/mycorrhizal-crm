import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { ApiError } from './api/client';
import {
  adoptContactEntityLink,
  deleteEntity,
  type Entity,
  type EntityContactLink,
  getEntity,
  listEntities,
  listEntityContacts,
  listEntityFieldValues,
  mergeEntity,
  replaceEntityFieldValues,
  restoreEntity,
  updateEntity,
} from './api/entities';
import {
  type FieldDefinition,
  type FieldValueInput,
  getFieldDefinitions,
} from './api/fieldDefinitions';
import { getTrashedEntities } from './api/trash';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import EntityDetailPage from './EntityDetailPage';

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

vi.mock('./api/entities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/entities')>();
  return {
    ...actual,
    getEntity: vi.fn(),
    updateEntity: vi.fn(),
    deleteEntity: vi.fn(),
    restoreEntity: vi.fn(),
    mergeEntity: vi.fn(),
    listEntities: vi.fn(),
    listEntityContacts: vi.fn(),
    listEntityFieldValues: vi.fn(),
    replaceEntityFieldValues: vi.fn(),
    adoptContactEntityLink: vi.fn(),
  };
});
vi.mock('./api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/fieldDefinitions')>();
  return { ...actual, getFieldDefinitions: vi.fn() };
});

vi.mock('./api/trash', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/trash')>();
  return { ...actual, getTrashedEntities: vi.fn() };
});
const trashMock = vi.mocked(getTrashedEntities);

const getMock = vi.mocked(getEntity);
const updateMock = vi.mocked(updateEntity);
const deleteMock = vi.mocked(deleteEntity);
const restoreMock = vi.mocked(restoreEntity);
const mergeMock = vi.mocked(mergeEntity);
const listMock = vi.mocked(listEntities);
const contactsMock = vi.mocked(listEntityContacts);
const valuesMock = vi.mocked(listEntityFieldValues);
const replaceMock = vi.mocked(replaceEntityFieldValues);
const adoptMock = vi.mocked(adoptContactEntityLink);
const defsMock = vi.mocked(getFieldDefinitions);

const acme: Entity = {
  id: 'e1',
  kind: 'organisation',
  name: 'Acme',
  core: { organization: { name: 'Acme' }, url: 'https://acme.test', notes: 'Big client' },
  sensitivity: 'normal',
  revision: 5,
  link_count: 3,
  projection_count: 2,
  created_at: '',
  updated_at: '',
};

function link(overrides: Partial<EntityContactLink> = {}): EntityContactLink {
  return {
    link_id: 'l1',
    contact_id: 11,
    contact_vcard_uid: 'u11',
    firstname: 'Alice',
    lastname: 'Anderson',
    role: 'employee',
    role_label: '',
    is_primary: true,
    sensitivity: 'normal',
    ...overrides,
  };
}

function renderPage(state?: unknown, id = 'e1') {
  return render(
    <SnackbarProvider>
      <DateFormatProvider>
        <MemoryRouter initialEntries={[{ pathname: `/entities/${id}`, state }]}>
          <Routes>
            <Route path="/entities/:id" element={<EntityDetailPage />} />
            <Route path="/entities" element={<div>entity list</div>} />
            <Route path="/contacts/:id" element={<div>contact page</div>} />
          </Routes>
        </MemoryRouter>
      </DateFormatProvider>
    </SnackbarProvider>,
  );
}

beforeEach(() => {
  getMock.mockResolvedValue(acme);
  contactsMock.mockResolvedValue([
    link(),
    link({
      link_id: 'l2',
      contact_id: 12,
      contact_vcard_uid: 'u12',
      firstname: 'Bob',
      lastname: 'Brown',
      role: 'owner',
      is_primary: false,
      period: { start: { year: 2019 }, end: { year: 2021 } },
    }),
  ]);
  valuesMock.mockResolvedValue([]);
  defsMock.mockResolvedValue({ field_definitions: [], total: 0, next_cursor: '', limit: 100 });
  listMock.mockResolvedValue({ entities: [], limit: 100, next_cursor: '' });
  trashMock.mockResolvedValue({ entities: [], total: 0, page: 1, limit: 100, retention_days: 30 });
});

test('shows the entity, its details and the linked people with role, period and primary', async () => {
  renderPage();
  expect(await screen.findByRole('heading', { level: 1, name: 'Acme' })).toBeInTheDocument();
  expect(screen.getByText('https://acme.test')).toBeInTheDocument();
  expect(screen.getByText('Big client')).toBeInTheDocument();
  // Two distinct contacts (Alice, Bob) even though the entity has 3 links in its count.
  expect(screen.getByText('Linked to 2 contacts')).toBeInTheDocument();
  const customFields = screen.getByRole('region', { name: 'Custom fields' });
  expect(
    within(customFields).getByText(
      'No custom fields for this kind yet. Add one under Settings → Contacts & Fields.',
    ),
  ).toBeInTheDocument();

  const people = screen.getByRole('region', { name: 'People' });
  const alice = within(people).getByRole('link', { name: 'Alice Anderson' });
  expect(alice).toHaveAttribute('href', '/contacts/11');
  expect(within(people).getByText('Employee')).toBeInTheDocument();
  expect(within(people).getByText('Primary')).toBeInTheDocument();
  expect(within(people).getByText('Owner')).toBeInTheDocument();
  expect(within(people).getByText('2019 – 2021')).toBeInTheDocument();
});

test('shows a not-found state when the entity is gone', async () => {
  getMock.mockRejectedValueOnce(new ApiError('Entity not found', 'NOT_FOUND', 404));
  renderPage();
  expect(await screen.findByText("This doesn't exist or was deleted.")).toBeInTheDocument();
});

test('edit saves with the current revision and refreshes the page', async () => {
  updateMock.mockResolvedValue({ ...acme, name: 'Acme Ltd', revision: 6 });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  fireEvent.change(screen.getByLabelText('Name *'), { target: { value: 'Acme Ltd' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByRole('heading', { name: 'Acme Ltd' })).toBeInTheDocument();
  expect(updateMock).toHaveBeenCalledWith('e1', expect.objectContaining({ name: 'Acme Ltd' }), 5);
});

test('custom fields for this kind are editable and saved as the full value set', async () => {
  const def = (id: string, label: string, target: FieldDefinition['target']): FieldDefinition => ({
    id,
    label,
    key: label.toLowerCase(),
    target,
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '',
    updated_at: '',
  });
  defsMock.mockResolvedValue({
    field_definitions: [
      def('d1', 'Account number', 'organisation'),
      def('d2', 'Favourite food', 'pet'),
      def('d3', 'Nickname', 'contact'),
    ],
    total: 3,
    next_cursor: '',
    limit: 100,
  });
  valuesMock.mockResolvedValue([
    {
      id: 1,
      field_definition_id: 'd1',
      entity_id: 'e1',
      value: 'A-1',
      created_at: '',
      updated_at: '',
    },
  ]);
  replaceMock.mockResolvedValue([]);
  renderPage();
  await screen.findByText('Account number');
  // Definitions of other targets never appear on this entity.
  expect(screen.queryByText('Favourite food')).not.toBeInTheDocument();
  expect(screen.queryByText('Nickname')).not.toBeInTheDocument();

  const region = screen.getByRole('region', { name: 'Custom fields' });
  fireEvent.click(within(region).getByLabelText(/^Edit\b/));
  fireEvent.change(within(region).getByRole('textbox'), { target: { value: 'B-2' } });
  fireEvent.click(within(region).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(replaceMock).toHaveBeenCalledWith('e1', [{ field_definition_id: 'd1', value: 'B-2' }]),
  );
});

test('concurrent custom-field saves preserve both values', async () => {
  const def = (id: string, label: string): FieldDefinition => ({
    id,
    label,
    key: label.toLowerCase(),
    target: 'organisation',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '',
    updated_at: '',
  });
  const toValues = (inputs: FieldValueInput[]) =>
    inputs.map((input, index) => ({
      id: index + 1,
      field_definition_id: input.field_definition_id,
      entity_id: 'e1',
      value: input.value,
      created_at: '',
      updated_at: '',
    }));
  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  const requests: FieldValueInput[][] = [];
  defsMock.mockResolvedValue({
    field_definitions: [def('d1', 'Account number'), def('d2', 'Registration')],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
  replaceMock.mockImplementation(async (_id, inputs) => {
    requests.push(inputs);
    if (requests.length === 1) await firstGate;
    return toValues(inputs);
  });
  renderPage();
  await screen.findByText('Account number');
  const region = screen.getByRole('region', { name: 'Custom fields' });
  const row = (label: string) =>
    within(region).getByText(label).parentElement?.parentElement as HTMLElement;

  const first = row('Account number');
  fireEvent.click(within(first).getByLabelText('Edit Account number'));
  fireEvent.change(within(first).getByRole('textbox'), { target: { value: 'A-1' } });
  fireEvent.click(within(first).getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(requests).toHaveLength(1));

  const second = row('Registration');
  fireEvent.click(within(second).getByLabelText('Edit Registration'));
  expect(within(second).getByRole('button', { name: 'Save' })).toBeEnabled();
  fireEvent.change(within(second).getByRole('textbox'), { target: { value: 'R-2' } });
  fireEvent.click(within(second).getByRole('button', { name: 'Save' }));
  await new Promise((resolve) => setTimeout(resolve, 0));
  expect(requests).toHaveLength(1);

  releaseFirst();
  await waitFor(() => expect(requests).toHaveLength(2));
  expect(requests[1]).toEqual([
    { field_definition_id: 'd1', value: 'A-1' },
    { field_definition_id: 'd2', value: 'R-2' },
  ]);
  expect(replaceMock).toHaveBeenLastCalledWith('e1', requests[1]);
  await waitFor(() => {
    expect(within(first).getByText('A-1')).toBeInTheDocument();
    expect(within(second).getByText('R-2')).toBeInTheDocument();
  });
});

test('a field-values load failure still renders the entity with no custom values', async () => {
  valuesMock.mockRejectedValueOnce(new Error('values down'));
  renderPage();
  expect(await screen.findByRole('heading', { level: 1, name: 'Acme' })).toBeInTheDocument();
  expect(
    screen.getByText(
      'No custom fields for this kind yet. Add one under Settings → Contacts & Fields.',
    ),
  ).toBeInTheDocument();
});

test('delete names how many contacts lose the organisation and deletes with the revision', async () => {
  deleteMock.mockResolvedValue({ message: 'ok', link_count: 3, projection_count: 2 });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  const dialog = await screen.findByRole('dialog', { name: 'Delete Acme?' });
  expect(
    within(dialog).getByText(
      'Acme is the primary organisation of 2 contacts; they will lose that organisation.',
    ),
  ).toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() => expect(deleteMock).toHaveBeenCalledWith('e1', 5));
  expect(adoptMock).not.toHaveBeenCalled();
  // Deleted state with a restore action instead of silently navigating away.
  expect(await screen.findByText('Acme was deleted')).toBeInTheDocument();
});

test('adopt-all copies the organisation into each current primary contact before deleting', async () => {
  contactsMock.mockResolvedValue([
    link(),
    link({ link_id: 'l3', contact_id: 13, firstname: 'Cy', lastname: 'Cole' }),
    // Not primary, and a primary that ended long ago: neither projects, so neither is adopted.
    link({ link_id: 'l2', contact_id: 12, is_primary: false }),
    link({ link_id: 'l4', contact_id: 14, period: { end: { year: 2001 } } }),
  ]);
  adoptMock.mockResolvedValue({} as never);
  deleteMock.mockResolvedValue({ message: 'ok', link_count: 4, projection_count: 2 });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(
    within(dialog).getByRole('checkbox', { name: /Keep the organisation on those contacts first/ }),
  );
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  await waitFor(() => expect(deleteMock).toHaveBeenCalled());
  expect(adoptMock.mock.calls.map((c) => [c[0], c[1]])).toEqual([
    [11, 'l1'],
    [13, 'l3'],
  ]);
});

test('if an adopt fails nothing is deleted and the error is shown', async () => {
  adoptMock.mockRejectedValue(new ApiError('nope', 'ERR', 500));
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('checkbox', { name: /Keep the organisation/ }));
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('so nothing was deleted');
  expect(deleteMock).not.toHaveBeenCalled();
});

test('restore brings the deleted entity back', async () => {
  deleteMock.mockResolvedValue({ message: 'ok', link_count: 3, projection_count: 2 });
  restoreMock.mockResolvedValue({
    entity: acme,
    links_revived: 3,
    same_name_live: false,
    skipped: [],
  });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: /^Delete\b/ }),
  );
  fireEvent.click(await screen.findByRole('button', { name: /^Restore\b/ }));
  await waitFor(() => expect(restoreMock).toHaveBeenCalledWith('e1'));
  expect(await screen.findByRole('heading', { name: 'Acme' })).toBeInTheDocument();
});

test('a restore that finds a live same-name entity warns about it', async () => {
  deleteMock.mockResolvedValue({ message: 'ok', link_count: 0, projection_count: 0 });
  restoreMock.mockResolvedValue({
    entity: acme,
    links_revived: 0,
    same_name_live: true,
    skipped: [],
  });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', { name: /^Delete\b/ }),
  );
  fireEvent.click(await screen.findByRole('button', { name: /^Restore\b/ }));
  expect(
    await screen.findByText(/Another one of this kind with the same name already exists/),
  ).toBeInTheDocument();
});

// #2743: the merge dialog describes the loser with the page's distinct linked contacts (2
// here; the detail entity's own link_count of 3 counts link rows) and the same-named
// survivor with its list link_count, so the two definitions are not mixed.
test('merge intro uses distinct contact counts for both same-named sides (#2743)', async () => {
  const dated = { ...acme, updated_at: '2026-03-05T10:00:00Z' };
  const twin: Entity = {
    ...dated,
    id: 'e2',
    link_count: 4,
    updated_at: '2026-04-19T10:00:00Z',
  };
  listMock.mockResolvedValue({ entities: [dated, twin], limit: 100, next_cursor: '' });
  getMock.mockImplementation(async (id) => (id === 'e2' ? { ...twin, link_count: 99 } : dated));
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  await screen.findByText('Linked to 2 contacts');
  fireEvent.click(screen.getByRole('button', { name: 'Merge into another…' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.mouseDown(within(dialog).getByLabelText('Merge into'));
  fireEvent.click(await screen.findByRole('option', { name: 'Acme' }));
  const intro = await within(dialog).findByText(/will be deleted and its contacts move to/);
  expect(intro.textContent).toMatch(
    /Acme \(updated .+, 2 contacts\) will be deleted and its contacts move to Acme \(updated .+, 4 contacts\)\./,
  );
});

test('merge intro omits the loser contact count when the linked contacts failed to load (#2743)', async () => {
  const dated = { ...acme, updated_at: '2026-03-05T10:00:00Z' };
  const twin: Entity = { ...dated, id: 'e2', link_count: 4, updated_at: '2026-04-19T10:00:00Z' };
  contactsMock.mockRejectedValue(new Error('contacts down'));
  listMock.mockResolvedValue({ entities: [dated, twin], limit: 100, next_cursor: '' });
  getMock.mockImplementation(async (id) => (id === 'e2' ? twin : dated));
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: 'Merge into another…' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.mouseDown(within(dialog).getByLabelText('Merge into'));
  fireEvent.click(await screen.findByRole('option', { name: 'Acme' }));
  const intro = await within(dialog).findByText(/will be deleted and its contacts move to/);
  // The detail entity's own link_count (3 link rows) is a different definition: not shown.
  expect(intro.textContent).toMatch(
    /^Acme \(updated [^,)]+\) will be deleted .* \(updated .+, 4 contacts\)\./,
  );
});

test('merge into another entity navigates to the survivor and offers to restore the loser', async () => {
  const other: Entity = { ...acme, id: 'e2', name: 'Acme Inc', core: {} };
  listMock.mockResolvedValue({ entities: [acme, other], limit: 100, next_cursor: '' });
  getMock.mockImplementation(async (id) => (id === 'e2' ? other : acme));
  mergeMock.mockResolvedValue({
    survivor: other,
    loser_id: 'e1',
    links_repointed: 3,
    links_collapsed: 0,
    primaries_demoted: [],
    field_values_moved: 0,
    field_values_dropped: [],
    resolved_fields: [],
    restore_scope: 'entity_only',
  });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: 'Merge into another…' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.mouseDown(within(dialog).getByLabelText('Merge into'));
  fireEvent.click(await screen.findByRole('option', { name: 'Acme Inc' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Merge' }));
  await waitFor(() => expect(mergeMock).toHaveBeenCalledWith('e1', { into: 'e2' }));
  expect(await screen.findByText('Acme was merged away')).toBeInTheDocument();
  restoreMock.mockResolvedValue({
    entity: acme,
    links_revived: 0,
    same_name_live: false,
    skipped: [],
  });
  fireEvent.click(screen.getByRole('button', { name: 'Restore Acme' }));
  await waitFor(() => expect(restoreMock).toHaveBeenCalledWith('e1'));
});

test('swapping the survivor to the viewed entity reloads it and shows the merged banner', async () => {
  const other: Entity = { ...acme, id: 'e2', name: 'Beta', core: { notes: 'Other note' } };
  const merged: Entity = {
    ...acme,
    core: { ...acme.core, notes: 'Copied from Beta' },
    link_count: 1,
  };
  let afterMerge = false;
  listMock.mockResolvedValue({ entities: [acme, other], limit: 100, next_cursor: '' });
  getMock.mockImplementation(async (id) => {
    if (id === 'e2') return other;
    return afterMerge ? merged : acme;
  });
  mergeMock.mockResolvedValue({
    survivor: merged,
    loser_id: 'e2',
    links_repointed: 1,
    links_collapsed: 0,
    primaries_demoted: [],
    field_values_moved: 0,
    field_values_dropped: [],
    resolved_fields: [],
    restore_scope: 'entity_only',
  });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: 'Merge into another…' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.mouseDown(within(dialog).getByLabelText('Merge into'));
  fireEvent.click(await screen.findByRole('option', { name: 'Beta' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Swap which one is kept' }));

  const getCallsBefore = getMock.mock.calls.filter(([id]) => id === 'e1').length;
  const contactsCallsBefore = contactsMock.mock.calls.filter(([id]) => id === 'e1').length;
  const valuesCallsBefore = valuesMock.mock.calls.filter(([id]) => id === 'e1').length;
  afterMerge = true;
  fireEvent.click(within(dialog).getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(mergeMock).toHaveBeenCalledWith('e2', { into: 'e1' }));
  await waitFor(() =>
    expect(getMock.mock.calls.filter(([id]) => id === 'e1').length).toBe(getCallsBefore + 1),
  );
  expect(contactsMock.mock.calls.filter(([id]) => id === 'e1').length).toBe(
    contactsCallsBefore + 1,
  );
  expect(valuesMock.mock.calls.filter(([id]) => id === 'e1').length).toBe(valuesCallsBefore + 1);
  expect(await screen.findByText('Copied from Beta')).toBeInTheDocument();
  expect(await screen.findByText('Beta was merged away')).toBeInTheDocument();
});

test('merge into another entity loads the survivor once', async () => {
  const other: Entity = { ...acme, id: 'e2', name: 'Acme Inc', core: { notes: 'Survivor note' } };
  listMock.mockResolvedValue({ entities: [acme, other], limit: 100, next_cursor: '' });
  getMock.mockImplementation(async (id) => (id === 'e2' ? other : acme));
  mergeMock.mockResolvedValue({
    survivor: other,
    loser_id: 'e1',
    links_repointed: 3,
    links_collapsed: 0,
    primaries_demoted: [],
    field_values_moved: 0,
    field_values_dropped: [],
    resolved_fields: [],
    restore_scope: 'entity_only',
  });
  renderPage();
  await screen.findByRole('heading', { name: 'Acme' });
  fireEvent.click(screen.getByRole('button', { name: 'Merge into another…' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.mouseDown(within(dialog).getByLabelText('Merge into'));
  fireEvent.click(await screen.findByRole('option', { name: 'Acme Inc' }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(mergeMock).toHaveBeenCalledWith('e1', { into: 'e2' }));
  expect(await screen.findByRole('heading', { name: 'Acme Inc' })).toBeInTheDocument();
  await waitFor(() => expect(screen.getByText('Survivor note')).toBeInTheDocument());
  expect(getMock.mock.calls.filter(([id]) => id === 'e2')).toHaveLength(1);
  expect(contactsMock.mock.calls.filter(([id]) => id === 'e2')).toHaveLength(1);
  expect(valuesMock.mock.calls.filter(([id]) => id === 'e2')).toHaveLength(1);
});

// #2702: "Linked to N contacts" counts distinct contacts, not links.
test('three links over two contacts read "Linked to 2 contacts" in the header and the delete dialog (#2702)', async () => {
  contactsMock.mockResolvedValue([
    link({ link_id: 'l1', contact_id: 11, role: 'owner' }),
    link({ link_id: 'l2', contact_id: 11, role: 'resident', is_primary: false }),
    link({ link_id: 'l3', contact_id: 12, firstname: 'Chen', lastname: 'Li', is_primary: false }),
  ]);
  renderPage();
  expect(await screen.findByText('Linked to 2 contacts')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  const dialog = await screen.findByRole('dialog', { name: 'Delete Acme?' });
  expect(within(dialog).getByText(/linked to 2 contacts in total/)).toBeInTheDocument();
});

test('when the people list fails to load the stored link count is still shown (#2702)', async () => {
  contactsMock.mockRejectedValue(new Error('boom'));
  renderPage();
  expect(await screen.findByText('Linked to 3 contacts')).toBeInTheDocument();
});

// #2708: an entity page whose id is no longer live (merged away or deleted)
// offers Restore instead of a bare not-found.
const mergedAway = {
  entity: { ...acme, id: 'e1', name: 'Acme' },
  deleted_at: '2026-10-01T00:00:00Z',
  purge_at: null,
  merged_into: 'e2',
  merged_into_name: 'Acme Inc',
};

test('a merged-away entity page offers Restore (#2708)', async () => {
  getMock.mockRejectedValue(new ApiError('Entity not found', 'NOT_FOUND', 404));
  trashMock.mockResolvedValue({
    entities: [mergedAway],
    total: 1,
    page: 1,
    limit: 100,
    retention_days: 30,
  });
  restoreMock.mockResolvedValue({
    entity: acme,
    links_revived: 0,
    same_name_live: false,
    skipped: [],
  });
  renderPage();
  expect(await screen.findByText('Acme was merged away')).toBeInTheDocument();
  expect(screen.queryByText("This doesn't exist or was deleted.")).not.toBeInTheDocument();
  getMock.mockResolvedValue(acme);
  fireEvent.click(screen.getByRole('button', { name: 'Restore Acme' }));
  await waitFor(() => expect(restoreMock).toHaveBeenCalledWith('e1'));
  expect(await screen.findByRole('heading', { level: 1, name: 'Acme' })).toBeInTheDocument();
});

test('a deleted (not merged) entity page offers Restore (#2708)', async () => {
  getMock.mockRejectedValue(new ApiError('Entity not found', 'NOT_FOUND', 404));
  trashMock.mockResolvedValue({
    entities: [{ ...mergedAway, merged_into: undefined, merged_into_name: undefined }],
    total: 1,
    page: 1,
    limit: 100,
    retention_days: 30,
  });
  renderPage();
  expect(await screen.findByText('Acme was deleted')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /^Restore\b/ })).toBeInTheDocument();
});

test('an id that is not in the trash either still shows not-found (#2708)', async () => {
  getMock.mockRejectedValue(new ApiError('Entity not found', 'NOT_FOUND', 404));
  renderPage();
  expect(await screen.findByText("This doesn't exist or was deleted.")).toBeInTheDocument();
});

test('if the trash lookup fails the page falls back to not-found (#2708)', async () => {
  getMock.mockRejectedValue(new ApiError('Entity not found', 'NOT_FOUND', 404));
  trashMock.mockRejectedValue(new Error('boom'));
  renderPage();
  expect(await screen.findByText("This doesn't exist or was deleted.")).toBeInTheDocument();
});

const orgField = (id: string, label: string): FieldDefinition => ({
  id,
  label,
  key: id,
  target: 'organisation',
  type: 'string',
  projection: 'internal-only',
  sensitivity: 'normal',
  position: 0,
  group: '',
  created_at: '',
  updated_at: '',
});

const storedValue = {
  id: 1,
  field_definition_id: 'd1',
  entity_id: 'e1',
  value: 'A-1',
  created_at: '',
  updated_at: '',
};

function seedOrgFields() {
  defsMock.mockResolvedValue({
    field_definitions: [orgField('d1', 'Account number'), orgField('d2', 'Registration')],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
}

test('a custom-field edit after the values failed to load does not drop the stored values', async () => {
  seedOrgFields();
  valuesMock.mockRejectedValue(new Error('values down'));
  renderPage();

  const region = await screen.findByRole('region', { name: 'Custom fields' });
  const alert = await within(region).findByRole('alert');
  // Names stay visible; nothing offers an edit, so no full-replace PUT can happen.
  expect(within(region).getByText('Registration')).toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Account number')).not.toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Registration')).not.toBeInTheDocument();
  expect(replaceMock).not.toHaveBeenCalled();

  // Retry repeats only the values request and restores values and controls.
  valuesMock.mockResolvedValue([storedValue]);
  getMock.mockClear();
  contactsMock.mockClear();
  defsMock.mockClear();
  fireEvent.click(within(alert).getByRole('button', { name: 'Retry' }));
  expect(await screen.findByLabelText('Edit Registration')).toBeInTheDocument();
  expect(within(region).getByText('A-1')).toBeInTheDocument();
  expect(within(region).queryByRole('alert')).not.toBeInTheDocument();
  expect(getMock).not.toHaveBeenCalled();
  expect(contactsMock).not.toHaveBeenCalled();
  expect(defsMock).not.toHaveBeenCalled();
});

test('a Retry that fails again keeps the error and no edit control', async () => {
  seedOrgFields();
  valuesMock.mockRejectedValue(new Error('values down'));
  renderPage();
  const region = await screen.findByRole('region', { name: 'Custom fields' });
  fireEvent.click(within(await within(region).findByRole('alert')).getByRole('button'));
  await waitFor(() => expect(valuesMock).toHaveBeenCalledTimes(2));
  expect(await within(region).findByRole('alert')).toBeInTheDocument();
  expect(screen.queryByLabelText('Edit Registration')).not.toBeInTheDocument();
});

test('a failed reload keeps the loaded values and edit controls', async () => {
  seedOrgFields();
  valuesMock.mockResolvedValueOnce([storedValue]).mockRejectedValue(new Error('values down'));
  deleteMock.mockResolvedValue(undefined as never);
  restoreMock.mockResolvedValue({ entity: acme, same_name_live: false } as never);
  replaceMock.mockResolvedValue([storedValue]);
  renderPage();
  await screen.findByLabelText('Edit Registration');

  // Delete then restore reloads the same entity in place.
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));
  const dialog = await screen.findByRole('dialog', { name: 'Delete Acme?' });
  fireEvent.click(within(dialog).getByRole('button', { name: /^Delete\b/ }));
  fireEvent.click(await screen.findByRole('button', { name: 'Restore' }));
  await waitFor(() => expect(valuesMock).toHaveBeenCalledTimes(2));

  const region = await screen.findByRole('region', { name: 'Custom fields' });
  await within(region).findByText('A-1');
  expect(within(region).queryByRole('alert')).not.toBeInTheDocument();
  fireEvent.click(within(region).getByLabelText('Edit Registration'));
  fireEvent.change(within(region).getByRole('textbox'), { target: { value: 'R-2' } });
  fireEvent.click(within(region).getByRole('button', { name: 'Save' }));
  await waitFor(() =>
    expect(replaceMock).toHaveBeenCalledWith('e1', [
      { field_definition_id: 'd1', value: 'A-1' },
      { field_definition_id: 'd2', value: 'R-2' },
    ]),
  );
});

test('a Retry answered after moving to another entity is not applied to it (#4372)', async () => {
  seedOrgFields();
  getMock.mockImplementation(async (id) => ({ ...acme, id }));
  let answer!: (v: (typeof storedValue)[]) => void;
  valuesMock
    .mockRejectedValueOnce(new Error('values down'))
    .mockReturnValueOnce(new Promise((resolve) => (answer = resolve)))
    .mockResolvedValue([{ ...storedValue, entity_id: 'e2', value: 'B-2' }]);
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <MemoryRouter initialEntries={['/entities/e1']}>
          <Link to="/entities/e2">other entity</Link>
          <Routes>
            <Route path="/entities/:id" element={<EntityDetailPage />} />
          </Routes>
        </MemoryRouter>
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  const region = await screen.findByRole('region', { name: 'Custom fields' });
  fireEvent.click(within(await within(region).findByRole('alert')).getByRole('button'));
  fireEvent.click(screen.getByRole('link', { name: 'other entity' }));
  await screen.findByText('B-2');
  await act(async () => answer([storedValue]));
  expect(screen.getByText('B-2')).toBeInTheDocument();
  expect(screen.queryByText('A-1')).not.toBeInTheDocument();
  expect(screen.getByLabelText('Edit Registration')).toBeInTheDocument();
});
