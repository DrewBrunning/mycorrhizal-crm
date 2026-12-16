import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { ApiError } from '../api/client';
import {
  type FieldDefinition,
  type FieldDefinitionInput,
  type FieldDefinitionMigrationPreview,
  migrateFieldDefinitionValues,
  previewFieldDefinitionMigration,
} from '../api/fieldDefinitions';
import { axeViolations } from '../testSupport/axe';
import MigrateFieldDialog from './MigrateFieldDialog';

afterEach(cleanup);

vi.mock('../api/fieldDefinitions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/fieldDefinitions')>();
  return {
    ...actual,
    previewFieldDefinitionMigration: vi.fn(),
    migrateFieldDefinitionValues: vi.fn(),
  };
});

const OLD: FieldDefinition = {
  id: 'old-1',
  label: 'Level',
  key: 'level',
  target: 'contact',
  type: 'string',
  projection: 'internal-only',
  sensitivity: 'normal',
  position: 0,
  group: '',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
};
const NEW_DEF: FieldDefinitionInput = { label: 'Level (number)', key: 'level_v2', type: 'number' };

function preview(
  over: Partial<FieldDefinitionMigrationPreview> = {},
): FieldDefinitionMigrationPreview {
  return {
    total_values: 5,
    migrated: 3,
    dropped: 2,
    drop_reasons: { invalid_value: 2 },
    sample_migrated_entity_ids: ['m1', 'm2'],
    sample_dropped_entity_ids: ['d1'],
    ...over,
  };
}

function renderDialog(over: Partial<React.ComponentProps<typeof MigrateFieldDialog>> = {}) {
  const props = {
    from: OLD,
    newDefinition: NEW_DEF,
    onClose: vi.fn(),
    onApplied: vi.fn(),
    onRetireOld: vi.fn(),
    ...over,
  };
  render(<MigrateFieldDialog {...props} />);
  return props;
}

beforeEach(() => {
  vi.mocked(previewFieldDefinitionMigration).mockReset();
  vi.mocked(migrateFieldDefinitionValues).mockReset();
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(preview());
});

const applyButton = () => screen.getByRole('button', { name: 'Migrate values' });

test('renders nothing while closed and writes nothing', () => {
  renderDialog({ from: null, newDefinition: null });
  expect(screen.queryByRole('dialog')).toBeNull();
  expect(previewFieldDefinitionMigration).not.toHaveBeenCalled();
});

test('opens with a read-only preview showing counts, reasons and bounded ids', async () => {
  renderDialog();
  expect(
    await screen.findByText('5 values: 3 will be migrated, 2 will be dropped.'),
  ).toBeInTheDocument();
  expect(previewFieldDefinitionMigration).toHaveBeenCalledWith('old-1', {
    new_definition: NEW_DEF,
    mapping: {},
  });
  expect(
    screen.getByText('2 values dropped: the value is not valid for the new field'),
  ).toBeInTheDocument();
  expect(screen.getByText('Dropped (record IDs): d1')).toBeInTheDocument();
  expect(screen.getByText('Migrated (record IDs): m1, m2')).toBeInTheDocument();
  expect(migrateFieldDefinitionValues).not.toHaveBeenCalled();
});

test('pluralises preview counts, confirmation and applied summary', async () => {
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(
    preview({
      total_values: 3,
      migrated: 1,
      dropped: 2,
      sample_migrated_entity_ids: ['m1'],
    }),
  );
  renderDialog();
  expect(
    await screen.findByText('3 values: 1 will be migrated, 2 will be dropped.'),
  ).toBeInTheDocument();
  expect(
    screen.getByRole('checkbox', {
      name: 'I understand: 1 value will be migrated and 2 dropped. Dropped values stay on the old field.',
    }),
  ).toBeInTheDocument();

  vi.mocked(migrateFieldDefinitionValues).mockResolvedValue({
    new_definition: { ...OLD, id: 'new-1', label: 'Level (number)', key: 'level_v2' },
    migrated: 1,
    dropped: 2,
    drop_reasons: { invalid_value: 2 },
  });
  fireEvent.click(screen.getByRole('checkbox'));
  fireEvent.click(applyButton());
  expect(
    await screen.findByText('Created "Level (number)": 1 value migrated, 2 dropped.'),
  ).toBeInTheDocument();
});

test('uses singular preview copy when the only value is dropped', async () => {
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(
    preview({
      total_values: 1,
      migrated: 0,
      dropped: 1,
      drop_reasons: { invalid_value: 1 },
      sample_migrated_entity_ids: [],
    }),
  );
  renderDialog();
  expect(
    await screen.findByText('1 value: 0 will be migrated, 1 will be dropped.'),
  ).toBeInTheDocument();
  expect(
    screen.getByRole('checkbox', {
      name: 'I understand: 0 values will be migrated and 1 dropped. Dropped values stay on the old field.',
    }),
  ).toBeInTheDocument();
});

test('Apply needs the explicit confirmation, then applies the previewed mapping', async () => {
  const props = renderDialog();
  await screen.findByText(/5 values: 3 will be migrated/);
  expect(applyButton()).toBeDisabled();
  expect(
    screen.getByRole('checkbox', {
      name: 'I understand: 3 values will be migrated and 2 dropped. Dropped values stay on the old field.',
    }),
  ).toBeInTheDocument();

  fireEvent.click(screen.getByRole('checkbox'));
  expect(applyButton()).toBeEnabled();

  vi.mocked(migrateFieldDefinitionValues).mockResolvedValue({
    new_definition: { ...OLD, id: 'new-1', label: 'Level (number)', key: 'level_v2' },
    migrated: 3,
    dropped: 2,
    drop_reasons: { invalid_value: 2 },
  });
  fireEvent.click(applyButton());

  await screen.findByText('Created "Level (number)": 3 values migrated, 2 dropped.');
  expect(migrateFieldDefinitionValues).toHaveBeenCalledWith('old-1', {
    new_definition: NEW_DEF,
    mapping: {},
  });
  expect(props.onApplied).toHaveBeenCalledTimes(1);
  // Applied counts equal the previewed counts.
  expect(vi.mocked(props.onApplied).mock.calls[0][0]).toMatchObject({ migrated: 3, dropped: 2 });

  // After apply the old field can be retired, or kept.
  fireEvent.click(screen.getByRole('button', { name: 'Retire old field' }));
  expect(props.onRetireOld).toHaveBeenCalledWith(OLD);
});

test('cancel writes nothing', async () => {
  const props = renderDialog();
  await screen.findByText(/5 values: 3 will be migrated/);
  fireEvent.click(screen.getByRole('checkbox'));
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(props.onClose).toHaveBeenCalled();
  expect(migrateFieldDefinitionValues).not.toHaveBeenCalled();
  expect(props.onApplied).not.toHaveBeenCalled();
});

test('editing the mapping invalidates the preview until it is refreshed', async () => {
  renderDialog();
  await screen.findByText(/5 values: 3 will be migrated/);
  fireEvent.click(screen.getByRole('checkbox'));

  fireEvent.click(screen.getByRole('button', { name: 'Add mapping' }));
  fireEvent.change(screen.getByLabelText('Old value'), { target: { value: 'high' } });
  fireEvent.change(screen.getByLabelText('New value'), { target: { value: '3' } });

  expect(
    screen.getByText('The mapping changed. Update the preview before applying.'),
  ).toBeInTheDocument();
  expect(applyButton()).toBeDisabled();
  expect(screen.getByRole('checkbox')).toBeDisabled();

  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(
    preview({ migrated: 5, dropped: 0, drop_reasons: {}, sample_dropped_entity_ids: [] }),
  );
  fireEvent.click(screen.getByRole('button', { name: 'Update preview' }));
  await screen.findByText('5 values: 5 will be migrated, 0 will be dropped.');
  expect(previewFieldDefinitionMigration).toHaveBeenLastCalledWith('old-1', {
    new_definition: NEW_DEF,
    mapping: { high: 3 },
  });
  // A refreshed preview needs a fresh confirmation.
  expect(screen.getByRole('checkbox')).not.toBeChecked();
  expect(screen.queryByText(/dropped: /)).toBeNull();

  fireEvent.click(screen.getByRole('button', { name: 'Remove mapping 1' }));
  expect(screen.queryByLabelText('Old value')).toBeNull();
});

test('a failed apply surfaces the error, keeps the dialog and reports nothing applied', async () => {
  const props = renderDialog();
  await screen.findByText(/5 values: 3 will be migrated/);
  fireEvent.click(screen.getByRole('checkbox'));
  vi.mocked(migrateFieldDefinitionValues).mockRejectedValue(
    new ApiError('rolled back', 'DATABASE_ERROR', 500),
  );
  fireEvent.click(applyButton());
  expect(await screen.findByRole('alert')).toHaveTextContent(/rolled back|nothing was changed/);
  expect(props.onApplied).not.toHaveBeenCalled();
  expect(screen.getByRole('button', { name: 'Cancel' })).toBeEnabled();
});

test('a failed preview shows the error and keeps Apply disabled', async () => {
  vi.mocked(previewFieldDefinitionMigration).mockRejectedValue(
    new ApiError('Field definition already exists', 'ALREADY_EXISTS', 409),
  );
  renderDialog();
  expect(await screen.findByRole('alert')).toHaveTextContent(/already exists/);
  expect(applyButton()).toBeDisabled();
  // Retrying after the user fixes it works.
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(preview());
  fireEvent.click(screen.getByRole('button', { name: 'Update preview' }));
  await screen.findByText(/5 values: 3 will be migrated/);
  await waitFor(() => expect(screen.queryByRole('alert')).toBeNull());
});

test('translates the multiple_values drop reason', async () => {
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(
    preview({ drop_reasons: { multiple_values: 1 } }),
  );
  renderDialog();
  expect(
    await screen.findByText(
      '1 value dropped: the value is a list that does not fit the new single-value field',
    ),
  ).toBeInTheDocument();
});

test('an unknown drop reason falls back to its raw code', async () => {
  vi.mocked(previewFieldDefinitionMigration).mockResolvedValue(
    preview({ drop_reasons: { some_future_reason: 1 } }),
  );
  renderDialog();
  expect(await screen.findByText('1 value dropped: some_future_reason')).toBeInTheDocument();
});

test('has no axe violations', async () => {
  renderDialog();
  await screen.findByText(/5 values: 3 will be migrated/);
  expect(await axeViolations(screen.getByRole('dialog'))).toEqual([]);
});
