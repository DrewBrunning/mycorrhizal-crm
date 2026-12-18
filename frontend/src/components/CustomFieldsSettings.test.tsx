import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import '../i18n/config';
import { ApiError } from '../api/client';
import {
  createFieldDefinition,
  type FieldDefinition,
  getFieldDefinitions,
  migrateFieldDefinitionValues,
  previewFieldDefinitionMigration,
  purgeFieldDefinition,
  reorderFieldDefinitions,
  restoreFieldDefinition,
  retireFieldDefinition,
  updateFieldDefinition,
} from '../api/fieldDefinitions';
import { SnackbarProvider } from '../context/SnackbarContext';
import { axeViolations } from '../testSupport/axe';
import CustomFieldsSettings from './CustomFieldsSettings';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(cleanup);

vi.mock('../api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/fieldDefinitions')>();
  return {
    ...actual,
    getFieldDefinitions: vi.fn(),
    createFieldDefinition: vi.fn(),
    updateFieldDefinition: vi.fn(),
    retireFieldDefinition: vi.fn(),
    restoreFieldDefinition: vi.fn(),
    purgeFieldDefinition: vi.fn(),
    reorderFieldDefinitions: vi.fn(),
    previewFieldDefinitionMigration: vi.fn(),
    migrateFieldDefinitionValues: vi.fn(),
  };
});

function definition(overrides: Partial<FieldDefinition> = {}): FieldDefinition {
  return {
    id: 'def-1',
    label: 'Pronouns',
    key: 'pronouns',
    target: 'contact',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

function response(definitions: FieldDefinition[]) {
  return {
    field_definitions: definitions,
    total: definitions.length,
    next_cursor: '',
    limit: 100,
  };
}

function renderSettings() {
  return render(
    <SnackbarProvider>
      <CustomFieldsSettings />
    </SnackbarProvider>,
  );
}

beforeEach(() => {
  vi.mocked(getFieldDefinitions).mockReset();
  vi.mocked(createFieldDefinition).mockReset();
  vi.mocked(updateFieldDefinition).mockReset();
  vi.mocked(retireFieldDefinition).mockReset();
  vi.mocked(restoreFieldDefinition).mockReset();
  vi.mocked(purgeFieldDefinition).mockReset();
  vi.mocked(reorderFieldDefinitions).mockReset();
  vi.mocked(previewFieldDefinitionMigration).mockReset();
  vi.mocked(migrateFieldDefinitionValues).mockReset();
  // The component now fetches on mount (issue #1210), so every test starts
  // from a fetched list; default to none unless a test overrides it.
  vi.mocked(getFieldDefinitions).mockResolvedValue(response([]));
});

test('fetches and renders existing definitions on mount', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));

  renderSettings();

  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());
  expect(getFieldDefinitions).toHaveBeenCalled();
});

test('shows the empty state when there are no definitions', async () => {
  renderSettings();

  await waitFor(() =>
    expect(screen.getByText('No custom fields defined yet.')).toBeInTheDocument(),
  );
});

test('creating a field opens the dialog and, on save, posts the input and refreshes', async () => {
  vi.mocked(getFieldDefinitions)
    .mockResolvedValueOnce(response([])) // mount
    .mockResolvedValueOnce(response([definition()])); // post-create refresh
  vi.mocked(createFieldDefinition).mockResolvedValue(definition());

  renderSettings();
  await waitFor(() => expect(getFieldDefinitions).toHaveBeenCalledTimes(1));

  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  expect(screen.getByText('Add Custom Field')).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Pronouns' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'pronouns' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(createFieldDefinition).toHaveBeenCalledWith(
      expect.objectContaining({ label: 'Pronouns', key: 'pronouns', type: 'string' }),
    ),
  );
  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());
});

test('a loaded definition lists type/sensitivity chips', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(
    response([
      definition({ id: 'def-2', label: 'Secret Note', type: 'text', sensitivity: 'secret' }),
    ]),
  );

  renderSettings();

  await waitFor(() => expect(screen.getByText('Secret Note')).toBeInTheDocument());
  expect(screen.getByText('Secret')).toBeInTheDocument();
});

test('editing a definition opens the dialog prefilled and saves via update', async () => {
  vi.mocked(getFieldDefinitions)
    .mockResolvedValueOnce(response([definition()])) // mount
    .mockResolvedValueOnce(response([definition({ label: 'Preferred Pronouns' })])); // refresh
  vi.mocked(updateFieldDefinition).mockResolvedValue(definition({ label: 'Preferred Pronouns' }));

  renderSettings();
  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^Edit\b/ }));
  expect(screen.getByText('Edit Custom Field')).toBeInTheDocument();
  const labelInput = screen.getByLabelText('Label *') as HTMLInputElement;
  expect(labelInput.value).toBe('Pronouns');
  // Key is read-only in edit mode.
  expect(screen.getByLabelText('Key *')).toBeDisabled();

  fireEvent.change(labelInput, { target: { value: 'Preferred Pronouns' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(updateFieldDefinition).toHaveBeenCalledWith(
      'def-1',
      expect.objectContaining({ label: 'Preferred Pronouns' }),
    ),
  );
  await waitFor(() => expect(screen.getByText('Preferred Pronouns')).toBeInTheDocument());
});

test('retiring a definition requires confirmation, says values are kept, and calls retire', async () => {
  vi.mocked(getFieldDefinitions)
    .mockResolvedValueOnce(response([definition()])) // mount
    .mockResolvedValueOnce(response([definition({ retired_at: '2026-02-01T00:00:00Z' })]));
  vi.mocked(retireFieldDefinition).mockResolvedValue(undefined);

  renderSettings();
  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Retire Pronouns' }));
  expect(retireFieldDefinition).not.toHaveBeenCalled();
  const dialog = screen.getByRole('dialog', { name: 'Retire field' });
  expect(dialog).toHaveTextContent('Pronouns');
  expect(dialog).toHaveTextContent('values are kept');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Retire' }));

  await waitFor(() => expect(retireFieldDefinition).toHaveBeenCalledWith('def-1'));
  // It leaves the active list and lands in the retired section.
  const retired = await screen.findByRole('region', { name: 'Retired fields' });
  expect(within(retired).getByText('Pronouns')).toBeInTheDocument();
  expect(screen.getByText('Custom field retired.')).toBeInTheDocument();
});

test('canceling the retire dialog retires nothing', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));

  renderSettings();
  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Retire Pronouns' }));
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

  expect(retireFieldDefinition).not.toHaveBeenCalled();
  await waitFor(() => expect(screen.queryByText('Retire field')).not.toBeInTheDocument());
  expect(screen.getByText('Pronouns')).toBeInTheDocument();
});

test('a failed retire closes the dialog without a success toast', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));
  vi.mocked(retireFieldDefinition).mockRejectedValue(new Error('boom'));

  renderSettings();
  await waitFor(() => expect(screen.getByText('Pronouns')).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: 'Retire Pronouns' }));
  fireEvent.click(
    within(screen.getByRole('dialog', { name: 'Retire field' })).getByRole('button', {
      name: 'Retire',
    }),
  );

  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  expect(screen.queryByText('Custom field retired.')).not.toBeInTheDocument();
});

describe('retired section', () => {
  const retiredDef = () =>
    definition({
      id: 'def-r',
      label: 'Old nickname',
      key: 'old_nickname',
      retired_at: '2026-02-01T00:00:00Z',
    });

  test('lists retired definitions separately from the active list, requesting include_retired', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition(), retiredDef()]));
    renderSettings();

    const retired = await screen.findByRole('region', { name: 'Retired fields' });
    expect(within(retired).getByText('Old nickname')).toBeInTheDocument();
    expect(within(retired).queryByText('Pronouns')).not.toBeInTheDocument();
    expect(getFieldDefinitions).toHaveBeenCalledWith(100, { includeRetired: true });
    // Retired rows offer no edit/reorder, only Restore and Delete permanently.
    expect(within(retired).queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument();
    expect(within(retired).getByRole('button', { name: 'Restore Old nickname' })).toBeVisible();
    expect(
      within(retired).getByRole('button', { name: 'Delete permanently: Old nickname' }),
    ).toBeVisible();
  });

  test('a retired field for another record kind shows its kind chip', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(
      response([{ ...retiredDef(), target: 'pet', type: 'enum' }]),
    );
    renderSettings();
    const retired = await screen.findByRole('region', { name: 'Retired fields' });
    expect(within(retired).getByText('old_nickname')).toBeInTheDocument();
    expect(within(retired).getByText('Pet')).toBeInTheDocument();
  });

  test('no retired section when nothing is retired', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));
    renderSettings();
    await screen.findByText('Pronouns');
    expect(screen.queryByRole('region', { name: 'Retired fields' })).not.toBeInTheDocument();
  });

  test('restoring calls restore and moves the field back to the active list', async () => {
    vi.mocked(getFieldDefinitions)
      .mockResolvedValueOnce(response([retiredDef()]))
      .mockResolvedValueOnce(response([definition({ id: 'def-r', label: 'Old nickname' })]));
    vi.mocked(restoreFieldDefinition).mockResolvedValue(definition({ id: 'def-r' }));
    renderSettings();

    fireEvent.click(await screen.findByRole('button', { name: 'Restore Old nickname' }));

    await waitFor(() => expect(restoreFieldDefinition).toHaveBeenCalledWith('def-r'));
    await waitFor(() =>
      expect(screen.queryByRole('region', { name: 'Retired fields' })).not.toBeInTheDocument(),
    );
    expect(screen.getByText('Old nickname')).toBeInTheDocument();
    expect(screen.getByText('Custom field restored.')).toBeInTheDocument();
  });

  test('a failed restore shows no success toast', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([retiredDef()]));
    vi.mocked(restoreFieldDefinition).mockRejectedValue(new Error('boom'));
    renderSettings();
    fireEvent.click(await screen.findByRole('button', { name: 'Restore Old nickname' }));
    await waitFor(() => expect(restoreFieldDefinition).toHaveBeenCalled());
    expect(screen.queryByText('Custom field restored.')).not.toBeInTheDocument();
  });

  test('purge needs the exact key typed before the confirm button enables', async () => {
    vi.mocked(getFieldDefinitions)
      .mockResolvedValueOnce(response([retiredDef()]))
      .mockResolvedValueOnce(response([]));
    vi.mocked(purgeFieldDefinition).mockResolvedValue(3);
    renderSettings();

    fireEvent.click(
      await screen.findByRole('button', { name: 'Delete permanently: Old nickname' }),
    );
    const dialog = screen.getByRole('dialog', { name: 'Delete field permanently?' });
    expect(dialog).toHaveTextContent('cannot be undone');
    const confirm = within(dialog).getByRole('button', { name: 'Delete permanently' });
    expect(confirm).toBeDisabled();

    const input = within(dialog).getByLabelText(/old_nickname/);
    fireEvent.change(input, { target: { value: 'old_nicknam' } });
    expect(confirm).toBeDisabled();
    fireEvent.click(confirm); // disabled: must not purge
    expect(purgeFieldDefinition).not.toHaveBeenCalled();

    fireEvent.change(input, { target: { value: 'old_nickname' } });
    expect(confirm).toBeEnabled();
    fireEvent.click(confirm);

    await waitFor(() => expect(purgeFieldDefinition).toHaveBeenCalledWith('def-r', 'old_nickname'));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByText('Field permanently deleted along with 3 values.')).toBeInTheDocument();
  });

  test('canceling the purge dialog purges nothing and a reopened dialog starts empty', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([retiredDef()]));
    renderSettings();

    fireEvent.click(
      await screen.findByRole('button', { name: 'Delete permanently: Old nickname' }),
    );
    fireEvent.change(screen.getByLabelText(/old_nickname/), { target: { value: 'old_nickname' } });
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(purgeFieldDefinition).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Delete permanently: Old nickname' }));
    expect(screen.getByLabelText(/old_nickname/)).toHaveValue('');
  });

  test('a failed purge closes the dialog without a success toast', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([retiredDef()]));
    vi.mocked(purgeFieldDefinition).mockRejectedValue(new Error('boom'));
    renderSettings();
    fireEvent.click(
      await screen.findByRole('button', { name: 'Delete permanently: Old nickname' }),
    );
    fireEvent.change(screen.getByLabelText(/old_nickname/), { target: { value: 'old_nickname' } });
    fireEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.queryByText(/permanently deleted/)).not.toBeInTheDocument();
  });

  test('purge success with one value uses the singular form and none omits the count', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([retiredDef()]));
    vi.mocked(purgeFieldDefinition).mockResolvedValueOnce(1).mockResolvedValueOnce(0);
    renderSettings();
    for (const expected of [
      'Field permanently deleted along with 1 value.',
      'Field permanently deleted.',
    ]) {
      fireEvent.click(
        await screen.findByRole('button', { name: 'Delete permanently: Old nickname' }),
      );
      fireEvent.change(screen.getByLabelText(/old_nickname/), {
        target: { value: 'old_nickname' },
      });
      fireEvent.click(screen.getByRole('button', { name: 'Delete permanently' }));
      expect(await screen.findByText(expected)).toBeInTheDocument();
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    }
  });
});

describe('guarded-edit refusals (ADR 0046 decision 2)', () => {
  async function saveRefused(error: ApiError) {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));
    vi.mocked(updateFieldDefinition).mockRejectedValue(error);
    renderSettings();
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(updateFieldDefinition).toHaveBeenCalled());
  }

  test('an incompatible-constraints refusal shows the translated count, never values', async () => {
    await saveRefused(
      new ApiError(
        'raw server english',
        'CONFLICT',
        409,
        undefined,
        undefined,
        'contact_field_definition_constraints_incompatible',
        { count: 2 },
      ),
    );
    const dialog = await screen.findByRole('dialog');
    expect(
      await within(dialog).findByText(
        '2 existing values would no longer be valid under the new constraints',
      ),
    ).toBeInTheDocument();
    // The dialog stays open so the user can adjust the constraint.
    expect(within(dialog).getByRole('button', { name: 'Save' })).toBeInTheDocument();
  });

  test('a type-change refusal shows its translated reason', async () => {
    await saveRefused(
      new ApiError(
        'raw',
        'CONFLICT',
        409,
        undefined,
        undefined,
        'contact_field_definition_shape_immutable',
      ),
    );
    expect(
      await screen.findByText(
        "A field definition's type and multi setting cannot be changed once values exist",
      ),
    ).toBeInTheDocument();
  });
});

test('a validation error in the dialog (missing label) blocks the save call', async () => {
  renderSettings();
  // Wait for the mount fetch to settle and the list (with its Add button) to render.
  await waitFor(() => expect(screen.getByRole('button', { name: 'Add' })).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(screen.getByText('Label is required.')).toBeInTheDocument();
  expect(createFieldDefinition).not.toHaveBeenCalled();
});

async function renderTwoDefinitions() {
  const first = definition({ id: 'a', label: 'Signal', position: 0 });
  const second = definition({ id: 'b', label: 'Telegram', position: 1 });
  vi.mocked(getFieldDefinitions).mockResolvedValue(response([first, second]));
  renderSettings();
  await waitFor(() => expect(screen.getByText('Signal')).toBeInTheDocument());
  return { first, second };
}

test('moving a definition down persists the swapped full order', async () => {
  const { first, second } = await renderTwoDefinitions();
  vi.mocked(reorderFieldDefinitions).mockResolvedValue([
    { ...second, position: 0 },
    { ...first, position: 1 },
  ]);

  fireEvent.click(screen.getByLabelText('Move Signal down'));

  await waitFor(() => expect(reorderFieldDefinitions).toHaveBeenCalledWith(['b', 'a']));
});

test('moving a definition up persists the swapped full order', async () => {
  const { first, second } = await renderTwoDefinitions();
  vi.mocked(reorderFieldDefinitions).mockResolvedValue([
    { ...second, position: 0 },
    { ...first, position: 1 },
  ]);

  fireEvent.click(screen.getByLabelText('Move Telegram up'));

  await waitFor(() => expect(reorderFieldDefinitions).toHaveBeenCalledWith(['b', 'a']));
});

test('the first definition cannot move up and the last cannot move down', async () => {
  await renderTwoDefinitions();

  expect(screen.getByLabelText('Move Signal up')).toBeDisabled();
  expect(screen.getByLabelText('Move Telegram down')).toBeDisabled();
  expect(screen.getByLabelText('Move Signal down')).toBeEnabled();
  expect(screen.getByLabelText('Move Telegram up')).toBeEnabled();
});

test("shows each definition's group and offers existing groups when editing", async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(
    response([definition({ group: 'Travel' }), definition({ id: 'def-2', label: 'Loose' })]),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('Travel')).toBeInTheDocument());
  fireEvent.click(screen.getAllByRole('button', { name: /^Edit\b/ })[0]);
  expect(await screen.findByLabelText('Group')).toHaveValue('Travel');
  fireEvent.mouseDown(screen.getByLabelText('Group'));
  expect(await screen.findByRole('option', { name: 'Travel' })).toBeInTheDocument();
});

test('a field that applies to an organisation, place or pet is labelled with its kind', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(
    response([
      definition({ id: 'a', label: 'Account number', target: 'organisation' }),
      definition({ id: 'b', label: 'Pronouns', target: 'contact' }),
    ]),
  );
  renderSettings();
  await waitFor(() => expect(screen.getByText('Account number')).toBeInTheDocument());
  expect(screen.getByText('Organisation')).toBeInTheDocument();
  // A contact field has no extra target chip: it is the default.
  expect(screen.queryByText('Contact')).not.toBeInTheDocument();
});

// Issue #2677: MUI's secondaryAction is absolutely positioned, so at narrow
// widths the row's buttons were drawn on top of the type/sensitivity chips. The
// actions are in the row's normal flow now (stacked under the chips below `sm`),
// and every one stays reachable.
test('row actions sit in the row flow, not absolutely positioned over the chips', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue(
    response([definition({ label: 'Pronouns', sensitivity: 'private' })]),
  );
  renderSettings();

  const row = (await screen.findByText('Pronouns')).closest('li') as HTMLElement;
  expect(row.querySelector('.MuiListItemSecondaryAction-root')).toBeNull();
  for (const name of ['Move Pronouns up', 'Move Pronouns down', 'Edit', 'Retire Pronouns']) {
    const button = screen.getByRole('button', { name });
    expect(row.contains(button)).toBe(true);
    let node: HTMLElement | null = button;
    while (node && node !== row) {
      expect(getComputedStyle(node).position, `${name} is absolutely positioned`).not.toBe(
        'absolute',
      );
      node = node.parentElement;
    }
  }
});

describe('accessibility', () => {
  const retired = definition({
    id: 'def-r',
    label: 'Old nickname',
    key: 'old_nickname',
    retired_at: '2026-02-01T00:00:00Z',
  });

  test('the active list with the retired section has no axe violations', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition(), retired]));
    renderSettings();
    await screen.findByRole('region', { name: 'Retired fields' });
    expect(await axeViolations()).toEqual([]);
  });

  test('the retire and purge dialogs have no axe violations', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition(), retired]));
    renderSettings();
    fireEvent.click(await screen.findByRole('button', { name: 'Retire Pronouns' }));
    await screen.findByRole('dialog', { name: 'Retire field' });
    expect(await axeViolations()).toEqual([]);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'Delete permanently: Old nickname' }));
    await screen.findByRole('dialog', { name: 'Delete field permanently?' });
    expect(await axeViolations()).toEqual([]);
  });
});

// ADR 0046 decision 2 / #3376: refused guarded edit -> migrate -> preview ->
// confirm -> apply -> retire old.
describe('breaking-change migration', () => {
  const shapeRefusal = () =>
    new ApiError(
      'refused',
      'INVALID_INPUT',
      400,
      { value_count: 4 } as unknown as Record<string, string>,
      undefined,
      'contact_field_definition_shape_immutable',
      {},
    );

  async function refuseTypeChange() {
    vi.mocked(getFieldDefinitions).mockResolvedValue(response([definition()]));
    vi.mocked(updateFieldDefinition).mockRejectedValue(shapeRefusal());
    renderSettings();
    await screen.findByText('Pronouns');
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await screen.findByRole('button', { name: 'Migrate to a new field' });
  }

  const previewOf = (migrated: number, dropped: number) => ({
    total_values: migrated + dropped,
    migrated,
    dropped,
    drop_reasons: dropped ? { invalid_value: dropped } : ({} as Record<string, number>),
    sample_migrated_entity_ids: ['m1'],
    sample_dropped_entity_ids: dropped ? ['d1'] : [],
  });

  test('migrates after explicit confirmation and then offers to retire the old field', async () => {
    await refuseTypeChange();
    vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(previewOf(3, 1));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));

    // Define step: the new key is suggested; nothing has been written yet.
    const key = await screen.findByLabelText(/^Key/);
    expect((key as HTMLInputElement).value).toBe('pronouns_v2');
    expect(createFieldDefinition).not.toHaveBeenCalled();
    expect(previewFieldDefinitionMigration).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Review migration' }));

    await screen.findByText('4 values: 3 will be migrated, 1 will be dropped.');
    expect(migrateFieldDefinitionValues).not.toHaveBeenCalled();

    vi.mocked(migrateFieldDefinitionValues).mockResolvedValue({
      new_definition: definition({ id: 'new-1', key: 'pronouns_v2' }),
      migrated: 3,
      dropped: 1,
      drop_reasons: { invalid_value: 1 },
    });
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate values' }));
    await screen.findByText(/values migrated, 1 dropped/);
    expect(await screen.findByText('3 values migrated to "Pronouns".')).toBeInTheDocument();
    // Applied counts equal the previewed counts, and the list was refreshed.
    expect(vi.mocked(getFieldDefinitions).mock.calls.length).toBeGreaterThan(1);

    // "Retire old field" reuses the existing retire confirmation.
    vi.mocked(retireFieldDefinition).mockResolvedValue(undefined);
    fireEvent.click(screen.getByRole('button', { name: 'Retire old field' }));
    const dialog = await screen.findByRole('dialog', { name: 'Retire field' });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Retire' }));
    await waitFor(() => expect(retireFieldDefinition).toHaveBeenCalledWith('def-1'));
  });

  test('uses singular migration copy when one value is migrated', async () => {
    await refuseTypeChange();
    vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(previewOf(1, 0));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Review migration' }));
    expect(
      await screen.findByText('1 value: 1 will be migrated, 0 will be dropped.'),
    ).toBeInTheDocument();
    expect(
      screen.getByRole('checkbox', {
        name: 'I understand: 1 value will be migrated and 0 dropped. Dropped values stay on the old field.',
      }),
    ).toBeInTheDocument();

    vi.mocked(migrateFieldDefinitionValues).mockResolvedValue({
      new_definition: definition({ id: 'new-1', key: 'pronouns_v2' }),
      migrated: 1,
      dropped: 0,
      drop_reasons: {},
    });
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate values' }));
    expect(
      await screen.findByText('Created "Pronouns": 1 value migrated, 0 dropped.'),
    ).toBeInTheDocument();
    expect(await screen.findByText('1 value migrated to "Pronouns".')).toBeInTheDocument();
  });

  test('cancelling the define step writes nothing', async () => {
    await refuseTypeChange();
    fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));
    await screen.findByRole('button', { name: 'Review migration' });
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(previewFieldDefinitionMigration).not.toHaveBeenCalled();
    expect(migrateFieldDefinitionValues).not.toHaveBeenCalled();
    expect(createFieldDefinition).not.toHaveBeenCalled();
  });

  test('cancelling at review (after a preview) writes nothing', async () => {
    await refuseTypeChange();
    vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(previewOf(4, 0));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Review migration' }));
    await screen.findByText('4 values: 4 will be migrated, 0 will be dropped.');
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(migrateFieldDefinitionValues).not.toHaveBeenCalled();
    expect(createFieldDefinition).not.toHaveBeenCalled();
  });

  test('a server rollback surfaces the error and leaves the field list unchanged', async () => {
    await refuseTypeChange();
    vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(previewOf(4, 0));
    vi.mocked(migrateFieldDefinitionValues).mockRejectedValue(
      new ApiError('Failed to migrate field values', 'DATABASE_ERROR', 500),
    );
    fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Review migration' }));
    await screen.findByText(/4 values: 4 will be migrated/);
    fireEvent.click(screen.getByRole('checkbox'));
    fireEvent.click(screen.getByRole('button', { name: 'Migrate values' }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      /Failed to migrate|nothing was changed/,
    );
    expect(screen.queryByRole('button', { name: 'Retire old field' })).toBeNull();
  });
});
