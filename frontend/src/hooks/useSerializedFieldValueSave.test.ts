import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import type { FieldValue, FieldValueInput } from '../api/fieldDefinitions';
import { useSerializedFieldValueSave } from './useSerializedFieldValueSave';

afterEach(cleanup);

const fieldValue = (definitionId: string, value: unknown): FieldValue => ({
  id: 1,
  field_definition_id: definitionId,
  entity_id: 'e1',
  value,
  created_at: '',
  updated_at: '',
});

const valuesFrom = (inputs: FieldValueInput[]): FieldValue[] =>
  inputs.map((input) => fieldValue(input.field_definition_id, input.value));

test('serialises saves and builds each payload from confirmed values when it starts', async () => {
  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  const replace = vi.fn(async (_scope: number, inputs: FieldValueInput[]) => {
    if (replace.mock.calls.length === 1) await firstGate;
    return valuesFrom(inputs);
  });
  const onSaved = vi.fn();
  const { result } = renderHook(() => useSerializedFieldValueSave(1, replace, onSaved));

  act(() => {
    result.current.syncValues([fieldValue('a', 'old'), fieldValue('b', 'keep')]);
  });

  let first!: Promise<void>;
  let second!: Promise<void>;
  act(() => {
    first = result.current.saveValue('a', 'new');
    second = result.current.saveValue('c', 'added');
  });
  await act(async () => {
    await Promise.resolve();
  });

  expect(replace).toHaveBeenCalledTimes(1);
  expect(replace).toHaveBeenLastCalledWith(1, [
    { field_definition_id: 'a', value: 'new' },
    { field_definition_id: 'b', value: 'keep' },
  ]);

  await act(async () => {
    releaseFirst();
    await Promise.all([first, second]);
  });

  expect(replace).toHaveBeenCalledTimes(2);
  expect(replace).toHaveBeenLastCalledWith(1, [
    { field_definition_id: 'a', value: 'new' },
    { field_definition_id: 'b', value: 'keep' },
    { field_definition_id: 'c', value: 'added' },
  ]);
  expect(onSaved).toHaveBeenCalledTimes(2);
});

test('a failed save leaves the confirmed values unchanged for the next save', async () => {
  const replace = vi
    .fn()
    .mockRejectedValueOnce(new Error('nope'))
    .mockImplementation(async (_scope: number, inputs: FieldValueInput[]) => valuesFrom(inputs));
  const { result } = renderHook(() => useSerializedFieldValueSave(1, replace, vi.fn()));
  act(() => {
    result.current.syncValues([fieldValue('a', 'old')]);
  });

  await act(async () => {
    await expect(result.current.saveValue('a', 'new')).rejects.toThrow('nope');
    await result.current.saveValue('b', 'next');
  });

  expect(replace).toHaveBeenLastCalledWith(1, [
    { field_definition_id: 'a', value: 'old' },
    { field_definition_id: 'b', value: 'next' },
  ]);
});

test('queued saves keep targeting their record after the scope changes', async () => {
  let releaseFirst!: () => void;
  const firstGate = new Promise<void>((resolve) => {
    releaseFirst = resolve;
  });
  const replace = vi.fn(async (scope: number, inputs: FieldValueInput[]) => {
    if (scope === 1 && replace.mock.calls.length === 1) await firstGate;
    return valuesFrom(inputs);
  });
  const onSaved = vi.fn();
  const { result, rerender } = renderHook(
    ({ scope }: { scope: number }) => useSerializedFieldValueSave(scope, replace, onSaved),
    { initialProps: { scope: 1 } },
  );
  act(() => {
    result.current.syncValues([fieldValue('a', 'old')]);
  });

  let first!: Promise<void>;
  let queued!: Promise<void>;
  act(() => {
    first = result.current.saveValue('a', 'new');
    queued = result.current.saveValue('b', 'queued');
  });
  rerender({ scope: 2 });
  act(() => {
    result.current.syncValues([fieldValue('x', 'two')]);
  });

  await act(async () => {
    releaseFirst();
    await Promise.all([first, queued]);
  });
  expect(replace).toHaveBeenCalledTimes(2);
  expect(replace.mock.calls[0][0]).toBe(1);
  expect(replace.mock.calls[1]).toEqual([
    1,
    [
      { field_definition_id: 'a', value: 'new' },
      { field_definition_id: 'b', value: 'queued' },
    ],
  ]);
  expect(onSaved).not.toHaveBeenCalled();

  await act(async () => {
    await result.current.saveValue('y', 'three');
  });
  expect(replace).toHaveBeenLastCalledWith(2, [
    { field_definition_id: 'x', value: 'two' },
    { field_definition_id: 'y', value: 'three' },
  ]);
  expect(onSaved).toHaveBeenCalledTimes(1);
});

test('saving with no record scope is a no-op', async () => {
  const replace = vi.fn();
  const { result } = renderHook(() => useSerializedFieldValueSave(undefined, replace, vi.fn()));
  await act(async () => {
    await result.current.saveValue('a', 'x');
  });
  expect(replace).not.toHaveBeenCalled();
});

test('saving before any values were confirmed rejects without a request', async () => {
  const replace = vi.fn(async (_scope: number, inputs: FieldValueInput[]) => valuesFrom(inputs));
  const { result } = renderHook(() => useSerializedFieldValueSave(1, replace, vi.fn()));

  await act(async () => {
    await expect(result.current.saveValue('a', 'x')).rejects.toThrow();
  });
  expect(replace).not.toHaveBeenCalled();

  // A confirmed empty list is a valid starting point.
  act(() => {
    result.current.syncValues([]);
  });
  await act(async () => {
    await result.current.saveValue('a', 'x');
  });
  expect(replace).toHaveBeenCalledWith(1, [{ field_definition_id: 'a', value: 'x' }]);
});
