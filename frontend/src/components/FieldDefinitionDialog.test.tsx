import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { ApiError } from '../api/client';
import type { FieldDefinition } from '../api/fieldDefinitions';
import { UserFacingError } from '../utils/userFacingError';
import FieldDefinitionDialog from './FieldDefinitionDialog';

afterEach(cleanup);

function renderDialog(props: Partial<React.ComponentProps<typeof FieldDefinitionDialog>> = {}) {
  const defaults: React.ComponentProps<typeof FieldDefinitionDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  return render(<FieldDefinitionDialog {...defaults} />);
}

function existingDef(overrides: Partial<FieldDefinition> = {}): FieldDefinition {
  return {
    id: 'def-1',
    label: 'Pronouns',
    key: 'pronouns',
    target: 'contact',
    type: 'enum',
    constraints: { values: ['she/her', 'he/him'], multi: true },
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

test('create mode shows label, key, type, and defaults', () => {
  renderDialog();
  // MUI appends " *" to required labels.
  expect(screen.getByLabelText('Label *')).toBeInTheDocument();
  expect(screen.getByLabelText('Key *')).toBeInTheDocument();
  expect(screen.getByLabelText('Type')).toBeInTheDocument();
  expect(screen.getByLabelText('Export mapping')).toBeInTheDocument();
  expect(screen.getByLabelText('Sensitivity')).toBeInTheDocument();
});

test('an enum definition saves its allowed values with multi', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Pronouns' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'pronouns' } });

  // Pick the enum type so the allowed-values editor appears.
  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(await screen.findByRole('option', { name: 'Choice' }));

  // Add two allowed values: click Add, then type into the newly added row.
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  fireEvent.change(screen.getAllByDisplayValue('')[0], { target: { value: 'she/her' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  fireEvent.change(screen.getAllByDisplayValue('')[0], { target: { value: 'he/him' } });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith({
    label: 'Pronouns',
    key: 'pronouns',
    type: 'enum',
    // multi:false is omitted (omitempty), matching the backend's FieldConstraints
    constraints: { values: ['she/her', 'he/him'] },
    projection: 'internal-only',
    sensitivity: 'normal',
    group: '',
  });
});

test('edit mode pre-fills the definition and disables the key field', () => {
  renderDialog({ definition: existingDef() });
  expect(screen.getByLabelText('Label *')).toHaveValue('Pronouns');
  const keyField = screen.getByLabelText('Key *');
  expect(keyField).toHaveValue('pronouns');
  expect(keyField).toBeDisabled();
});

test('an empty enum value list is rejected before save', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Size' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'size' } });
  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(await screen.findByRole('option', { name: 'Choice' }));

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(
    await screen.findByText('Enum fields need at least one allowed value.'),
  ).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('a blank label is rejected before save', () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'size' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(screen.getByText('Label is required.')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('a blank key is rejected before save in create mode', () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Size' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(screen.getByText('Key is required.')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
});

test('edit mode does not require a key (it is disabled, not validated)', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave, definition: existingDef({ type: 'string', constraints: {} }) });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(screen.queryByText('Key is required.')).not.toBeInTheDocument();
});

test('a vCard projection requires a property name before saving, then round-trips it on save', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Pronouns' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'pronouns' } });

  fireEvent.mouseDown(screen.getByLabelText('Export mapping'));
  fireEvent.click(await screen.findByRole('option', { name: 'vCard property' }));

  // No name yet -- rejected before save.
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('A vCard property name is required.')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();

  fireEvent.change(screen.getByLabelText('vCard property name *'), {
    target: { value: 'PRONOUNS' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith(expect.objectContaining({ projection: 'vcard:X-PRONOUNS' }));
});

test('edit mode decodes an existing vcard: projection back into the property-name field', () => {
  renderDialog({ definition: existingDef({ type: 'string', projection: 'vcard:X-NICKNAME' }) });

  expect(screen.getByLabelText('Export mapping')).toHaveTextContent('vCard property');
  expect(screen.getByLabelText('vCard property name *')).toHaveValue('NICKNAME');
});

test('a number field builds min/max constraints from the entered values', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Age' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'age' } });
  fireEvent.mouseDown(screen.getByLabelText('Type'));
  fireEvent.click(await screen.findByRole('option', { name: 'Number' }));

  fireEvent.change(screen.getByLabelText('Min'), { target: { value: '1' } });
  fireEvent.change(screen.getByLabelText('Max'), { target: { value: '120' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith(
    expect.objectContaining({ constraints: { min: 1, max: 120 } }),
  );
});

test('a string field builds maxLength/pattern constraints from the entered values', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });

  // Default type is already "string".
  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Zip' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'zip' } });
  fireEvent.change(screen.getByLabelText('Max length'), { target: { value: '10' } });
  fireEvent.change(screen.getByLabelText('Pattern (regex)'), { target: { value: '^[0-9]{5}$' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave).toHaveBeenCalledWith(
    expect.objectContaining({ constraints: { maxLength: 10, pattern: '^[0-9]{5}$' } }),
  );
});

test('a rejected save surfaces the thrown Error message and re-enables the form', async () => {
  const onSave = vi.fn().mockRejectedValue(new UserFacingError('field key already exists'));
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Size' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'size' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('field key already exists')).toBeInTheDocument();
  // The dialog stayed open and the Save button is usable again (not stuck on "Saving...").
  expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled();
});

test('a rejected save with a non-Error value falls back to the generic message', async () => {
  const onSave = vi.fn().mockRejectedValue('server exploded');
  renderDialog({ onSave });

  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Size' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'size' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Failed to save custom field.')).toBeInTheDocument();
});

test('the group is trimmed and sent on create', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });
  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Hotel' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'hotel' } });
  fireEvent.change(screen.getByLabelText('Group'), { target: { value: '  Travel  ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0].group).toBe('Travel');
});

test('edit mode pre-fills the group and clearing it sends an empty string', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave, definition: existingDef({ group: 'Travel' }) });
  expect(screen.getByLabelText('Group')).toHaveValue('Travel');
  fireEvent.change(screen.getByLabelText('Group'), { target: { value: '' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0].group).toBe('');
});

test('existing group labels are offered as suggestions', async () => {
  renderDialog({ groupSuggestions: ['Travel', 'Work'] });
  fireEvent.mouseDown(screen.getByLabelText('Group'));
  expect(await screen.findByRole('option', { name: 'Work' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('option', { name: 'Travel' }));
  expect(screen.getByLabelText('Group')).toHaveValue('Travel');
});

test('a group over 100 characters is rejected before save; exactly 100 is allowed', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });
  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Hotel' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'hotel' } });
  fireEvent.change(screen.getByLabelText('Group'), { target: { value: 'x'.repeat(101) } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('Group must be at most 100 characters.')).toBeInTheDocument();
  expect(onSave).not.toHaveBeenCalled();
  fireEvent.change(screen.getByLabelText('Group'), { target: { value: 'x'.repeat(100) } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
});

test('a server 400 on the group is surfaced', async () => {
  const onSave = vi
    .fn()
    .mockRejectedValue(new UserFacingError('group must be at most 100 characters'));
  renderDialog({ onSave, definition: existingDef({ group: 'Travel' }) });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('group must be at most 100 characters')).toBeInTheDocument();
});

// ADR 0043 decision 5 / issue #2301: a custom field can target an organisation,
// place or pet, not only a contact. Without a way to choose it, the entity
// page's custom-fields section could never have a definition to show.
test('create mode lets the field apply to an organisation, place or pet', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });
  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'Account number' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'account_number' } });
  fireEvent.mouseDown(screen.getByLabelText('Applies to'));
  fireEvent.click(await screen.findByRole('option', { name: 'Organisation' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0]).toMatchObject({
    target: 'organisation',
    projection: 'internal-only',
  });
});

test('a contact field sends no target (the default) and keeps the export mapping', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ onSave });
  fireEvent.change(screen.getByLabelText('Label *'), { target: { value: 'X' } });
  fireEvent.change(screen.getByLabelText('Key *'), { target: { value: 'x' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0]).not.toHaveProperty('target');
});

test('only contact fields can be mapped into vCard exports', async () => {
  renderDialog();
  expect(screen.getByLabelText('Export mapping')).toBeInTheDocument();
  fireEvent.mouseDown(screen.getByLabelText('Applies to'));
  fireEvent.click(await screen.findByRole('option', { name: 'Pet' }));
  expect(screen.queryByLabelText('Export mapping')).not.toBeInTheDocument();
});

test('the target of an existing field is shown but cannot change', () => {
  renderDialog({ definition: existingDef({ target: 'place' }) });
  const applies = screen.getByLabelText('Applies to');
  expect(applies).toHaveAttribute('aria-disabled', 'true');
});

function refusal(reasonCode: string, details: Record<string, unknown>) {
  return new ApiError(
    'refused',
    'INVALID_INPUT',
    400,
    details as unknown as Record<string, string>,
    undefined,
    reasonCode,
    {},
  );
}

test('a guarded-edit refusal shows reason, count and ids with a Migrate action', async () => {
  const onMigrate = vi.fn();
  const onClose = vi.fn();
  const onSave = vi.fn().mockRejectedValue(
    refusal('contact_field_definition_constraints_incompatible', {
      incompatible_count: 7,
      incompatible_entity_ids: ['e1', 'e2'],
    }),
  );
  renderDialog({
    definition: existingDef({ type: 'string', constraints: {} }),
    onSave,
    onMigrate,
    onClose,
  });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent(
    '7 existing values would no longer be valid under the new constraints',
  );
  expect(alert).toHaveTextContent('Examples (record IDs): e1, e2');

  fireEvent.click(screen.getByRole('button', { name: 'Migrate to a new field' }));
  expect(onClose).toHaveBeenCalled();
  expect(onMigrate).toHaveBeenCalledWith(
    expect.objectContaining({ key: 'pronouns', type: 'string', label: 'Pronouns' }),
  );
});

test('a type/multi refusal shows the existing value count', async () => {
  const onSave = vi
    .fn()
    .mockRejectedValue(refusal('contact_field_definition_shape_immutable', { value_count: 1 }));
  renderDialog({ definition: existingDef(), onSave, onMigrate: vi.fn() });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('1 existing value uses this field.');
  expect(alert).toHaveTextContent('type and multi setting cannot be changed');
});

test('a refusal without a migrate handler keeps the plain error message', async () => {
  const onSave = vi
    .fn()
    .mockRejectedValue(refusal('contact_field_definition_shape_immutable', { value_count: 1 }));
  renderDialog({ definition: existingDef(), onSave });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await screen.findByText(/cannot be changed once values exist/);
  expect(screen.queryByRole('button', { name: 'Migrate to a new field' })).toBeNull();
});

test('migration mode seeds the form from the attempted edit and only hands back the input', async () => {
  const onSave = vi.fn().mockResolvedValue(undefined);
  const from = existingDef({ type: 'string', key: 'level', label: 'Level', constraints: {} });
  renderDialog({
    migration: {
      from,
      seed: { label: 'Level (number)', key: 'level', type: 'number', constraints: { min: 1 } },
    },
    onSave,
  });
  expect(screen.getByText('Migrate to a new field')).toBeInTheDocument();
  expect((screen.getByLabelText(/^Label/) as HTMLInputElement).value).toBe('Level (number)');
  // The key is pre-suggested as a NEW key and stays editable; the target is fixed.
  const key = screen.getByLabelText(/^Key/) as HTMLInputElement;
  expect(key.value).toBe('level_v2');
  expect(key).toBeEnabled();
  fireEvent.click(screen.getByRole('button', { name: 'Review migration' }));
  await vi.waitFor(() => expect(onSave).toHaveBeenCalled());
  expect(onSave.mock.calls[0][0]).toMatchObject({
    key: 'level_v2',
    type: 'number',
    constraints: { min: 1 },
  });
});
