import { describe, expect, test } from 'vitest';
import { ApiError } from '../api/client';
import type { FieldDefinitionInput } from '../api/fieldDefinitions';
import {
  buildMigrationMapping,
  type MappingRow,
  parseGuardedEditRefusal,
  REASON_CONSTRAINTS_INCOMPATIBLE,
  suggestMigrationKey,
} from './customFieldMigration';

function apiError(reasonCode: string, details: Record<string, unknown>, status = 400) {
  return new ApiError(
    'refused',
    'INVALID_INPUT',
    status,
    details as unknown as Record<string, string>,
    undefined,
    reasonCode,
    {},
  );
}

describe('parseGuardedEditRefusal', () => {
  test('reads the shape-immutable refusal with its value count', () => {
    const refusal = parseGuardedEditRefusal(
      apiError('contact_field_definition_shape_immutable', { value_count: 12 }),
    );
    expect(refusal).toEqual({
      reasonCode: 'contact_field_definition_shape_immutable',
      count: 12,
      entityIds: [],
    });
  });

  test('reads the constraints-incompatible refusal with a bounded id sample', () => {
    const refusal = parseGuardedEditRefusal(
      apiError('contact_field_definition_constraints_incompatible', {
        incompatible_count: 9,
        incompatible_entity_ids: ['a', 'b', 'c', 'd', 'e', 'f', 'g'],
      }),
    );
    expect(refusal?.count).toBe(9);
    expect(refusal?.entityIds).toEqual(['a', 'b', 'c', 'd', 'e']);
  });

  test('falls back to the reason params count when details carry none', () => {
    const err = new ApiError(
      'r',
      'CONFLICT',
      409,
      undefined,
      undefined,
      REASON_CONSTRAINTS_INCOMPATIBLE,
      {
        count: 2,
      },
    );
    expect(parseGuardedEditRefusal(err)?.count).toBe(2);
  });

  test('ignores malformed details and non-refusal errors', () => {
    expect(parseGuardedEditRefusal(new Error('x'))).toBeNull();
    expect(parseGuardedEditRefusal(apiError('something_else', {}))).toBeNull();
    const odd = parseGuardedEditRefusal(
      apiError('contact_field_definition_constraints_incompatible', {
        incompatible_count: 'many',
        incompatible_entity_ids: [1, 'ok', null],
      }),
    );
    expect(odd).toEqual({
      reasonCode: 'contact_field_definition_constraints_incompatible',
      count: 0,
      entityIds: ['ok'],
    });
    const none = parseGuardedEditRefusal(
      new ApiError(
        'r',
        'INVALID_INPUT',
        400,
        undefined,
        undefined,
        'contact_field_definition_shape_immutable',
      ),
    );
    expect(none?.count).toBe(0);
  });
});

describe('buildMigrationMapping', () => {
  const rows = (...pairs: Array<[string, string]>): MappingRow[] =>
    pairs.map(([from, to], i) => ({ id: i, from, to }));
  const def = (patch: Partial<FieldDefinitionInput>): FieldDefinitionInput => ({
    label: 'L',
    key: 'k',
    type: 'string',
    ...patch,
  });

  test('skips blank-source rows and coerces to a number for a number field', () => {
    expect(
      buildMigrationMapping(rows(['high', '3'], ['', '9'], ['low', 'x']), def({ type: 'number' })),
    ).toEqual({
      high: 3,
      low: 'x',
    });
  });

  test('coerces booleans and wraps multi targets in an array', () => {
    expect(
      buildMigrationMapping(rows(['yes', 'true'], ['no', 'false']), def({ type: 'boolean' })),
    ).toEqual({
      yes: true,
      no: false,
    });
    expect(buildMigrationMapping(rows(['a', 'b']), def({ constraints: { multi: true } }))).toEqual({
      a: ['b'],
    });
  });

  test('keeps text targets as strings and returns an empty mapping for no rows', () => {
    expect(buildMigrationMapping(rows(['a', '1']), def({}))).toEqual({ a: '1' });
    expect(buildMigrationMapping([], def({}))).toEqual({});
  });
});

test('suggestMigrationKey appends _v2 and bumps an existing suffix', () => {
  expect(suggestMigrationKey('level')).toBe('level_v2');
  expect(suggestMigrationKey('level_v2')).toBe('level_v3');
});
