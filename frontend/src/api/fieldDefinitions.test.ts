import { afterEach, describe, expect, test, vi } from 'vitest';
import {
  createFieldDefinition,
  editorToWireValue,
  emptyEditorValue,
  type FieldDefinition,
  type FieldType,
  fieldValueToDisplay,
  getFieldDefinitions,
  isEditorValueEmpty,
  migrateFieldDefinitionValues,
  previewFieldDefinitionMigration,
  purgeFieldDefinition,
  reorderFieldDefinitions,
  replaceContactFieldValues,
  restoreFieldDefinition,
  wireToEditorValue,
} from './fieldDefinitions';

afterEach(() => {
  vi.unstubAllGlobals();
});

function def(overrides: Partial<FieldDefinition> & { type: FieldType }): FieldDefinition {
  return {
    id: 'def-1',
    label: 'Label',
    key: 'key',
    target: 'contact',
    projection: 'internal-only',
    sensitivity: 'normal',
    position: 0,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    ...overrides,
  };
}

// T6/T7's wire <-> editor serialization is the highest-risk frontend logic:
// a value's JSON shape depends on both FieldDefinition.Type and
// Constraints.Multi, and getting it wrong silently corrupts stored data. Every
// type is asserted in both directions plus the empty cases.

describe('wire <-> editor serialization', () => {
  test('scalar string round-trips as a bare JSON string', () => {
    const d = def({ type: 'string' });
    expect(wireToEditorValue(d, 'Al')).toBe('Al');
    expect(editorToWireValue(d, 'Al')).toBe('Al');
    expect(isEditorValueEmpty(d, '')).toBe(true);
    expect(isEditorValueEmpty(d, 'Al')).toBe(false);
  });

  test('number serializes editor text into a JSON number', () => {
    const d = def({ type: 'number', constraints: { min: 0, max: 10 } });
    expect(wireToEditorValue(d, 7)).toBe('7');
    expect(editorToWireValue(d, '7')).toBe(7);
    expect(editorToWireValue(d, 'abc')).toBe(null);
  });

  test('an untouched optional boolean stays unset; false is a real value', () => {
    const d = def({ type: 'boolean' });
    expect(wireToEditorValue(d, true)).toBe(true);
    expect(wireToEditorValue(d, false)).toBe(false);
    expect(wireToEditorValue(d, undefined)).toBeUndefined();
    expect(editorToWireValue(d, true)).toBe(true);
    expect(editorToWireValue(d, false)).toBe(false);
    expect(isEditorValueEmpty(d, false)).toBe(false);
    expect(isEditorValueEmpty(d, undefined)).toBe(true);
    expect(emptyEditorValue(d)).toBeUndefined();
  });

  test('an untouched Multi boolean element is dropped, not saved as false', () => {
    const d = def({ type: 'boolean', constraints: { multi: true } });
    expect(wireToEditorValue(d, [true, false])).toEqual([true, false]);
    expect(editorToWireValue(d, [true, false])).toEqual([true, false]);
    expect(editorToWireValue(d, [true, undefined])).toEqual([true]);
    expect(isEditorValueEmpty(d, [undefined])).toBe(true);
    expect(isEditorValueEmpty(d, [false])).toBe(false);
  });

  test('enum round-trips as a JSON string', () => {
    const d = def({ type: 'enum', constraints: { values: ['S', 'M', 'L'] } });
    expect(wireToEditorValue(d, 'M')).toBe('M');
    expect(editorToWireValue(d, 'M')).toBe('M');
  });

  test('Multi enum round-trips as a JSON array of strings', () => {
    const d = def({ type: 'enum', constraints: { values: ['she/her', 'he/him'], multi: true } });
    expect(wireToEditorValue(d, ['she/her', 'he/him'])).toEqual(['she/her', 'he/him']);
    expect(editorToWireValue(d, ['she/her', 'he/him'])).toEqual(['she/her', 'he/him']);
    expect(isEditorValueEmpty(d, [])).toBe(true);
    expect(isEditorValueEmpty(d, ['she/her'])).toBe(false);
  });

  test('Multi number round-trips each element as a JSON number', () => {
    const d = def({ type: 'number', constraints: { multi: true } });
    expect(wireToEditorValue(d, [1, 2])).toEqual(['1', '2']);
    expect(editorToWireValue(d, ['1', '2'])).toEqual([1, 2]);
  });

  test('a non-array wire value for a Multi field degrades to empty', () => {
    const d = def({ type: 'string', constraints: { multi: true } });
    expect(wireToEditorValue(d, 'not-an-array')).toEqual([]);
  });

  test('emptyEditorValue is per-type', () => {
    expect(emptyEditorValue(def({ type: 'string' }))).toBe('');
    expect(emptyEditorValue(def({ type: 'boolean' }))).toBeUndefined();
    expect(emptyEditorValue(def({ type: 'string', constraints: { multi: true } }))).toEqual([]);
  });

  test('fieldValueToDisplay joins Multi with "; " and stringifies scalars', () => {
    const multi = def({ type: 'enum', constraints: { values: ['a'], multi: true } });
    expect(fieldValueToDisplay(multi, ['a', 'b'])).toBe('a; b');
    const bool = def({ type: 'boolean' });
    expect(fieldValueToDisplay(bool, true)).toBe('true');
    expect(fieldValueToDisplay(bool, false)).toBe('false');
    expect(fieldValueToDisplay(bool, undefined)).toBe('');
    const str = def({ type: 'string' });
    expect(fieldValueToDisplay(str, 'x')).toBe('x');
    expect(fieldValueToDisplay(str, undefined)).toBe('');
  });
});

describe('field definition API calls', () => {
  test('getFieldDefinitions GETs the list endpoint with a page/limit query', async () => {
    const created = def({ type: 'string' });
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ field_definitions: [created], total: 1, page: 1, limit: 100 }),
      }),
    );
    const response = await getFieldDefinitions(100);
    expect(response.field_definitions[0]).toEqual(created);
  });

  test('createFieldDefinition POSTs and unwraps {field_definition: ...}', async () => {
    const created = def({ type: 'enum', constraints: { values: ['a', 'b'], multi: true } });
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ field_definition: created }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const result = await createFieldDefinition({
      label: 'Pronouns',
      key: 'pronouns',
      type: 'enum',
      constraints: { values: ['a', 'b'], multi: true },
    });

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/field-definitions');
    expect(init.method).toBe('POST');
    expect(result.id).toBe('def-1');
  });

  test('reorderFieldDefinitions PUTs the full order and returns the reordered list', async () => {
    const first = def({ type: 'string', id: 'b', position: 0 });
    const second = def({ type: 'string', id: 'a', position: 1 });
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ field_definitions: [first, second] }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const result = await reorderFieldDefinitions(['b', 'a']);

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/field-definitions/reorder');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(init.body)).toEqual({ order: ['b', 'a'] });
    expect(result.map((d) => d.id)).toEqual(['b', 'a']);
  });

  test('reorderFieldDefinitions rejects with the parsed error on a failed response', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: false,
      status: 400,
      statusText: 'Bad Request',
      json: async () => ({
        error: { message: 'must include every field definition', code: 'INVALID_INPUT' },
      }),
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(reorderFieldDefinitions(['a'])).rejects.toThrow(
      'must include every field definition',
    );
  });

  test('reorderFieldDefinitions tolerates an absent collection key', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({}),
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(reorderFieldDefinitions(['a'])).resolves.toEqual([]);
  });

  test('replaceContactFieldValues PUTs the full set and returns the saved values', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({
        message: 'Field values saved successfully',
        field_values: [{ id: 1, field_definition_id: 'def-1', entity_id: 'uid', value: 'x' }],
      }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const result = await replaceContactFieldValues(42, [
      { field_definition_id: 'def-1', value: 'x' },
    ]);

    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/contacts/42/field-values');
    expect(init.method).toBe('PUT');
    expect(result[0].value).toBe('x');
  });
  test('getFieldDefinitions drops retired rows unless include_retired is requested', async () => {
    const active = def({ type: 'string', id: 'a' });
    const retired = def({ type: 'string', id: 'r', retired_at: '2026-02-01T00:00:00Z' });
    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      json: async () => ({ field_definitions: [active, retired], total: 2, limit: 100 }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const activeOnly = await getFieldDefinitions(100);
    expect(activeOnly.field_definitions.map((d) => d.id)).toEqual(['a']);
    expect(fetchMock.mock.calls[0][0]).not.toContain('include_retired');

    const all = await getFieldDefinitions(100, { includeRetired: true });
    expect(all.field_definitions.map((d) => d.id)).toEqual(['a', 'r']);
    expect(fetchMock.mock.calls[1][0]).toContain('include_retired=true');
  });

  test('restoreFieldDefinition POSTs to /restore and unwraps the definition', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ message: 'ok', field_definition: { id: 'f1' } }),
    });
    vi.stubGlobal('fetch', fetchMock);
    await expect(restoreFieldDefinition('f1')).resolves.toEqual({ id: 'f1' });
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/field-definitions/f1/restore');
    expect(init.method).toBe('POST');
  });

  test('purgeFieldDefinition DELETEs /purge with the confirm key and returns the count', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ message: 'ok', values_deleted: 3 }),
    });
    vi.stubGlobal('fetch', fetchMock);
    await expect(purgeFieldDefinition('f1', 'my key&x')).resolves.toBe(3);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/field-definitions/f1/purge?confirm=my+key%26x');
    expect(init.method).toBe('DELETE');
  });

  test('restore and purge reject with the parsed error on a failed response', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: false,
        status: 409,
        json: async () => ({ error: { code: 'CONFLICT', message: 'nope' } }),
      }),
    );
    await expect(restoreFieldDefinition('f1')).rejects.toThrow('nope');
    await expect(purgeFieldDefinition('f1', 'k')).rejects.toThrow('nope');
  });
});

describe('migration API (ADR 0046 decision 2)', () => {
  const input = {
    new_definition: { label: 'Level', key: 'level', type: 'number' as const },
    mapping: { high: 3 },
  };

  test('previewFieldDefinitionMigration POSTs /migrate/preview and unwraps migration_preview', async () => {
    const preview = {
      total_values: 2,
      migrated: 1,
      dropped: 1,
      drop_reasons: { invalid_value: 1 },
      sample_migrated_entity_ids: ['e1'],
      sample_dropped_entity_ids: ['e2'],
    };
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({ ok: true, json: async () => ({ migration_preview: preview }) });
    vi.stubGlobal('fetch', fetchMock);
    await expect(previewFieldDefinitionMigration('f1', input)).resolves.toEqual(preview);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/field-definitions/f1/migrate/preview');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual(input);
  });

  test('migrateFieldDefinitionValues POSTs /migrate and unwraps migration', async () => {
    const result = { new_definition: { id: 'n1' }, migrated: 2, dropped: 0, drop_reasons: {} };
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({ ok: true, json: async () => ({ migration: result }) });
    vi.stubGlobal('fetch', fetchMock);
    await expect(migrateFieldDefinitionValues('f1', input)).resolves.toEqual(result);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toMatch(/\/field-definitions\/f1\/migrate$/);
    expect(init.method).toBe('POST');
  });

  test('both reject with the parsed error on a failed response', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: false,
        status: 409,
        json: async () => ({ error: { code: 'CONFLICT', message: 'key exists' } }),
      }),
    );
    await expect(previewFieldDefinitionMigration('f1', input)).rejects.toThrow('key exists');
    await expect(migrateFieldDefinitionValues('f1', input)).rejects.toThrow('key exists');
  });
});
