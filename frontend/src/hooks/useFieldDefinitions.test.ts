import { act, cleanup, renderHook, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import type { FieldDefinition } from '../api/fieldDefinitions';
import {
  createFieldDefinition,
  getContactFieldValues,
  getFieldDefinitions,
  purgeFieldDefinition,
  reorderFieldDefinitions,
  replaceContactFieldValues,
  restoreFieldDefinition,
  retireFieldDefinition,
  updateFieldDefinition,
} from '../api/fieldDefinitions';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import { UserFacingError } from '../utils/userFacingError';
import { useContactFieldValues, useFieldDefinitions } from './useFieldDefinitions';

// This codebase's vitest setup does not auto-cleanup between tests.
afterEach(cleanup);

vi.mock('../api/fieldDefinitions', () => ({
  getContactFieldValues: vi.fn().mockResolvedValue([]),
  replaceContactFieldValues: vi.fn().mockResolvedValue([]),
  getFieldDefinitions: vi.fn().mockResolvedValue({ field_definitions: [] }),
  createFieldDefinition: vi.fn(),
  updateFieldDefinition: vi.fn(),
  retireFieldDefinition: vi.fn(),
  restoreFieldDefinition: vi.fn(),
  purgeFieldDefinition: vi.fn(),
  reorderFieldDefinitions: vi.fn(),
}));

// mockResolvedValue outlives clearAllMocks, so restore the empty defaults for
// every test: CI shuffles the order.
beforeEach(() => {
  vi.mocked(getContactFieldValues).mockReset().mockResolvedValue([]);
  vi.mocked(replaceContactFieldValues).mockReset().mockResolvedValue([]);
});

function definition(id: string, label: string, position: number): FieldDefinition {
  return {
    id,
    label,
    key: id,
    target: 'contact',
    type: 'string',
    projection: 'internal-only',
    sensitivity: 'normal',
    position,
    group: '',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
  };
}

/**
 * These pin an identity contract, not behaviour, because that is what broke:
 * `refresh` is listed in ContactDetailPage's main fetch effect's dependency
 * array, and that effect's body calls setRecord/setNotes/setActivities. If
 * `refresh` changes identity on every render, the effect re-runs on every
 * render, its own setState calls trigger another render, and the page enters
 * an unconditional render->fetch loop -- measured at ~600 API requests during
 * a single 1.3s e2e test, sustained until the page unmounts.
 *
 * The trigger is that every caller passes the notifier as an inline
 * `{ showError }` object literal, so `notifier` is a fresh identity on every
 * render even though `showError` itself is a stable useCallback. Holding it in
 * a dep array is therefore never safe here. The `rerender` calls below pass a
 * new literal each time on purpose -- that is exactly what a real re-render
 * does.
 */
test('refresh keeps a stable identity when the caller passes a fresh notifier literal', async () => {
  const showError = vi.fn();
  const { result, rerender } = renderHook(({ notifier }) => useContactFieldValues(1, notifier), {
    initialProps: { notifier: { showError } },
  });

  await waitFor(() => expect(result.current.loading).toBe(false));
  const first = result.current.refresh;

  rerender({ notifier: { showError } });
  rerender({ notifier: { showError } });

  expect(result.current.refresh).toBe(first);
});

test('save keeps a stable identity when the caller passes a fresh notifier literal', async () => {
  const showError = vi.fn();
  const { result, rerender } = renderHook(({ notifier }) => useContactFieldValues(1, notifier), {
    initialProps: { notifier: { showError } },
  });

  await waitFor(() => expect(result.current.loading).toBe(false));
  const first = result.current.save;

  rerender({ notifier: { showError } });

  expect(result.current.save).toBe(first);
});

// The identity contract above is worthless if it holds by simply ignoring the
// contactId, so pin the other half: a genuine id change must still produce a
// new callback, or the page would keep fetching the previous contact's values.
test('refresh takes a new identity when the contact id actually changes', async () => {
  const showError = vi.fn();
  const { result, rerender } = renderHook(({ id }) => useContactFieldValues(id, { showError }), {
    initialProps: { id: 1 },
  });

  await waitFor(() => expect(result.current.loading).toBe(false));
  const first = result.current.refresh;

  rerender({ id: 2 });

  expect(result.current.refresh).not.toBe(first);
});

// --- handleMove (issue #1210) ---

test('handleMove swaps adjacent definitions and persists the full order in one call', async () => {
  const first = definition('a', 'Signal', 0);
  const second = definition('b', 'Telegram', 1);
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [first, second],
    total: 2,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(reorderFieldDefinitions).mockResolvedValue([
    { ...second, position: 0 },
    { ...first, position: 1 },
  ]);

  const { result } = renderHook(() => useFieldDefinitions());
  await act(async () => {
    await result.current.refresh();
  });
  expect(result.current.definitions.map((d) => d.id)).toEqual(['a', 'b']);

  await act(async () => {
    await result.current.handleMove('a', 1);
  });

  expect(reorderFieldDefinitions).toHaveBeenCalledWith(['b', 'a']);
  expect(result.current.definitions.map((d) => d.id)).toEqual(['b', 'a']);
});

test('handleMove at the list boundary does not call the API', async () => {
  vi.mocked(getFieldDefinitions).mockResolvedValue({
    field_definitions: [definition('a', 'Signal', 0)],
    total: 1,
    next_cursor: '',
    limit: 100,
  });
  vi.mocked(reorderFieldDefinitions).mockClear();

  const { result } = renderHook(() => useFieldDefinitions());
  await act(async () => {
    await result.current.refresh();
  });

  await act(async () => {
    await result.current.handleMove('a', -1);
  });

  expect(reorderFieldDefinitions).not.toHaveBeenCalled();
});

// --- behavior pins (issue #1662) ---

function page(defs: FieldDefinition[]) {
  return { field_definitions: defs, total: defs.length, next_cursor: '', limit: 100 };
}

function deferred<T>() {
  let resolve!: (v: T) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

describe('behavior', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    silenceAppConsoleErrors();
    vi.mocked(getFieldDefinitions).mockResolvedValue(page([]));
  });
  afterEach(() => vi.restoreAllMocks());

  test('useFieldDefinitions starts empty and idle, and refresh loads up to 100 definitions', async () => {
    const d = deferred<ReturnType<typeof page>>();
    vi.mocked(getFieldDefinitions).mockReturnValue(d.promise);
    const { result } = renderHook(() => useFieldDefinitions());
    expect(result.current.definitions).toEqual([]);
    expect(result.current.loading).toBe(false);
    expect(result.current.error).toBeNull();
    expect(getFieldDefinitions).not.toHaveBeenCalled();

    act(() => {
      void result.current.refresh();
    });
    await waitFor(() => expect(result.current.loading).toBe(true));
    expect(getFieldDefinitions).toHaveBeenCalledWith(100, { includeRetired: false });
    await act(async () => {
      d.resolve(page([definition('a', 'A', 0)]));
    });
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.definitions.map((x) => x.id)).toEqual(['a']);
  });

  test('refresh falls back to an empty list when the response omits field_definitions', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue({} as never);
    const { result } = renderHook(() => useFieldDefinitions());
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.definitions).toEqual([]);
  });

  test('refresh surfaces a failure, logs the operation, and a later refresh clears the error', async () => {
    vi.mocked(getFieldDefinitions).mockRejectedValueOnce(new UserFacingError('nope'));
    const { result } = renderHook(() => useFieldDefinitions());
    await act(async () => {
      await result.current.refresh();
    });
    expect(result.current.error).toBe('nope');
    expect(result.current.loading).toBe(false);
    expect(console.error).toHaveBeenCalledWith(
      '[fetching custom field definitions] Error:',
      expect.anything(),
    );

    const d = deferred<ReturnType<typeof page>>();
    vi.mocked(getFieldDefinitions).mockReturnValueOnce(d.promise);
    act(() => {
      void result.current.refresh();
    });
    await waitFor(() => expect(result.current.loading).toBe(true));
    expect(result.current.error).toBeNull();
    await act(async () => {
      d.resolve(page([]));
    });
  });

  test.each([
    ['handleCreate', 'creating custom field'],
    ['handleUpdate', 'updating custom field'],
    ['handleRetire', 'retiring custom field'],
  ] as const)('%s calls the API, then reloads the list', async (name, _op) => {
    vi.mocked(createFieldDefinition).mockResolvedValue(definition('n', 'N', 0));
    vi.mocked(updateFieldDefinition).mockResolvedValue(definition('n', 'N', 0));
    vi.mocked(retireFieldDefinition).mockResolvedValue(undefined);
    vi.mocked(getFieldDefinitions).mockResolvedValue(page([definition('n', 'N', 0)]));
    const input = { label: 'N' } as never;
    const { result } = renderHook(() => useFieldDefinitions());
    await act(async () => {
      if (name === 'handleCreate') await result.current.handleCreate(input);
      else if (name === 'handleUpdate') await result.current.handleUpdate('n', input);
      else await result.current.handleRetire('n');
    });
    if (name === 'handleCreate') expect(createFieldDefinition).toHaveBeenCalledWith(input);
    if (name === 'handleUpdate') expect(updateFieldDefinition).toHaveBeenCalledWith('n', input);
    if (name === 'handleRetire') expect(retireFieldDefinition).toHaveBeenCalledWith('n');
    expect(getFieldDefinitions).toHaveBeenCalledTimes(1);
    expect(result.current.definitions.map((x) => x.id)).toEqual(['n']);
  });

  test.each([
    ['handleCreate', createFieldDefinition, 'creating custom field'],
    ['handleUpdate', updateFieldDefinition, 'updating custom field'],
    ['handleRetire', retireFieldDefinition, 'retiring custom field'],
  ] as const)(
    '%s notifies, logs its operation, rethrows, and skips the reload on failure',
    async (name, api, op) => {
      vi.mocked(api).mockRejectedValue(new UserFacingError('denied'));
      const showError = vi.fn();
      const { result } = renderHook(() => useFieldDefinitions({ showError }));
      await act(async () => {
        const call =
          name === 'handleCreate'
            ? result.current.handleCreate({} as never)
            : name === 'handleUpdate'
              ? result.current.handleUpdate('x', {} as never)
              : result.current.handleRetire('x');
        await expect(call).rejects.toThrow('denied');
      });
      expect(showError).toHaveBeenCalledWith('denied');
      expect(console.error).toHaveBeenCalledWith(`[${op}] Error:`, expect.anything());
      expect(getFieldDefinitions).not.toHaveBeenCalled();
    },
  );

  test('with includeRetired it splits the list into active and retired and asks the API for both', async () => {
    const retired = { ...definition('r', 'R', 1), retired_at: '2026-02-01T00:00:00Z' };
    vi.mocked(getFieldDefinitions).mockResolvedValue(page([definition('a', 'A', 0), retired]));
    const { result } = renderHook(() => useFieldDefinitions(undefined, { includeRetired: true }));
    await act(async () => {
      await result.current.refresh();
    });
    expect(getFieldDefinitions).toHaveBeenCalledWith(100, { includeRetired: true });
    expect(result.current.definitions.map((x) => x.id)).toEqual(['a']);
    expect(result.current.retiredDefinitions.map((x) => x.id)).toEqual(['r']);
  });

  test('without includeRetired the retired list stays empty', async () => {
    vi.mocked(getFieldDefinitions).mockResolvedValue(page([definition('a', 'A', 0)]));
    const { result } = renderHook(() => useFieldDefinitions());
    await act(async () => {
      await result.current.refresh();
    });
    expect(getFieldDefinitions).toHaveBeenCalledWith(100, { includeRetired: false });
    expect(result.current.retiredDefinitions).toEqual([]);
  });

  test('handleRestore and handlePurge call the API with the id (and key) then reload', async () => {
    vi.mocked(restoreFieldDefinition).mockResolvedValue(definition('r', 'R', 0));
    vi.mocked(purgeFieldDefinition).mockResolvedValue(4);
    vi.mocked(getFieldDefinitions).mockResolvedValue(page([]));
    const { result } = renderHook(() => useFieldDefinitions());
    let count = -1;
    await act(async () => {
      await result.current.handleRestore('r');
      count = await result.current.handlePurge('r', 'the_key');
    });
    expect(restoreFieldDefinition).toHaveBeenCalledWith('r');
    expect(purgeFieldDefinition).toHaveBeenCalledWith('r', 'the_key');
    expect(count).toBe(4);
    expect(getFieldDefinitions).toHaveBeenCalledTimes(2);
  });

  test.each([
    ['restore', 'restoring custom field'],
    ['purge', 'purging custom field'],
  ] as const)('a failed %s notifies, logs, rethrows and skips the reload', async (which, op) => {
    vi.mocked(restoreFieldDefinition).mockRejectedValue(new UserFacingError('denied'));
    vi.mocked(purgeFieldDefinition).mockRejectedValue(new UserFacingError('denied'));
    const showError = vi.fn();
    const { result } = renderHook(() => useFieldDefinitions({ showError }));
    await act(async () => {
      const call =
        which === 'restore'
          ? result.current.handleRestore('x')
          : result.current.handlePurge('x', 'k');
      await expect(call).rejects.toThrow('denied');
    });
    expect(showError).toHaveBeenCalledWith('denied');
    expect(console.error).toHaveBeenCalledWith(`[${op}] Error:`, expect.anything());
    expect(getFieldDefinitions).not.toHaveBeenCalled();
  });

  async function loaded(ids: string[]) {
    vi.mocked(getFieldDefinitions).mockResolvedValue(
      page(ids.map((id, i) => definition(id, id, i))),
    );
    const showError = vi.fn();
    const hook = renderHook(() => useFieldDefinitions({ showError }));
    await act(async () => {
      await hook.result.current.refresh();
    });
    return { ...hook, showError };
  }

  test('handleMove ignores an unknown id', async () => {
    const { result } = await loaded(['a', 'b']);
    await act(async () => {
      await result.current.handleMove('zzz', 1);
    });
    expect(reorderFieldDefinitions).not.toHaveBeenCalled();
  });

  test('handleMove past the bottom or top edge does not call the API', async () => {
    const { result } = await loaded(['a', 'b']);
    await act(async () => {
      await result.current.handleMove('b', 1);
      await result.current.handleMove('a', -1);
    });
    expect(reorderFieldDefinitions).not.toHaveBeenCalled();
  });

  test('handleMove swaps a middle definition with the neighbor in either direction', async () => {
    const { result } = await loaded(['a', 'b', 'c']);
    vi.mocked(reorderFieldDefinitions).mockResolvedValue([]);
    await act(async () => {
      await result.current.handleMove('b', 1);
    });
    expect(reorderFieldDefinitions).toHaveBeenLastCalledWith(['a', 'c', 'b']);
  });

  test('handleMove up swaps with the previous definition', async () => {
    const { result } = await loaded(['a', 'b', 'c']);
    vi.mocked(reorderFieldDefinitions).mockResolvedValue([]);
    await act(async () => {
      await result.current.handleMove('c', -1);
    });
    expect(reorderFieldDefinitions).toHaveBeenLastCalledWith(['a', 'c', 'b']);
  });

  test('handleMove reports a failed reorder, keeps the list, and rethrows', async () => {
    const { result, showError } = await loaded(['a', 'b']);
    vi.mocked(reorderFieldDefinitions).mockRejectedValue(new UserFacingError('conflict'));
    await act(async () => {
      await expect(result.current.handleMove('a', 1)).rejects.toThrow('conflict');
    });
    expect(showError).toHaveBeenCalledWith('conflict');
    expect(console.error).toHaveBeenCalledWith(
      '[reordering custom fields] Error:',
      expect.anything(),
    );
    expect(result.current.definitions.map((x) => x.id)).toEqual(['a', 'b']);
  });

  test('mutating handlers always use the latest notifier', async () => {
    vi.mocked(createFieldDefinition).mockRejectedValue(new UserFacingError('c'));
    vi.mocked(updateFieldDefinition).mockRejectedValue(new UserFacingError('u'));
    vi.mocked(retireFieldDefinition).mockRejectedValue(new UserFacingError('d'));
    const first = vi.fn();
    const second = vi.fn();
    const { result, rerender } = renderHook(({ n }) => useFieldDefinitions(n), {
      initialProps: { n: { showError: first } },
    });
    rerender({ n: { showError: second } });
    await act(async () => {
      await expect(result.current.handleCreate({} as never)).rejects.toThrow();
      await expect(result.current.handleUpdate('x', {} as never)).rejects.toThrow();
      await expect(result.current.handleRetire('x')).rejects.toThrow();
    });
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledTimes(3);
  });

  test('handleMove sees definitions loaded after the hook first rendered, and the latest notifier', async () => {
    const first = vi.fn();
    const second = vi.fn();
    vi.mocked(getFieldDefinitions).mockResolvedValue(
      page([definition('a', 'a', 0), definition('b', 'b', 1)]),
    );
    vi.mocked(reorderFieldDefinitions).mockRejectedValue(new UserFacingError('x'));
    const { result, rerender } = renderHook(({ n }) => useFieldDefinitions(n), {
      initialProps: { n: { showError: first } },
    });
    await act(async () => {
      await result.current.refresh();
    });
    rerender({ n: { showError: second } });
    await act(async () => {
      await expect(result.current.handleMove('a', 1)).rejects.toThrow('x');
    });
    expect(first).not.toHaveBeenCalled();
    expect(second).toHaveBeenCalledWith('x');
  });

  describe('useContactFieldValues', () => {
    const fv = (defId: string, value: unknown) =>
      ({ id: `v-${defId}`, field_definition_id: defId, value }) as never;

    test('starts empty and idle', () => {
      const { result } = renderHook(() => useContactFieldValues(1));
      expect(result.current.values).toEqual([]);
      expect(result.current.loading).toBe(false);
      expect(result.current.error).toBeNull();
      expect(result.current.valuesByDefinition.size).toBe(0);
    });

    test('refresh with no contact id and no override does nothing', async () => {
      const { result } = renderHook(() => useContactFieldValues(undefined));
      await act(async () => {
        await result.current.refresh();
      });
      expect(getContactFieldValues).not.toHaveBeenCalled();
      expect(result.current.loading).toBe(false);
    });

    test('refresh fetches for the contact id, indexing values by definition, with loading around it', async () => {
      const d = deferred<never[]>();
      vi.mocked(getContactFieldValues).mockReturnValue(d.promise as never);
      const { result } = renderHook(() => useContactFieldValues(7));
      act(() => {
        void result.current.refresh();
      });
      await waitFor(() => expect(result.current.loading).toBe(true));
      expect(getContactFieldValues).toHaveBeenCalledWith(7);
      await act(async () => {
        d.resolve([fv('d1', 'x'), fv('d2', 5)] as never[]);
      });
      await waitFor(() => expect(result.current.loading).toBe(false));
      expect(result.current.values).toHaveLength(2);
      expect(result.current.valuesByDefinition.get('d1')).toBe('x');
      expect(result.current.valuesByDefinition.get('d2')).toBe(5);
    });

    test('an override id wins over the hook contact id, and rescues an undefined one', async () => {
      vi.mocked(getContactFieldValues).mockResolvedValue([]);
      const { result } = renderHook(() => useContactFieldValues(undefined));
      await act(async () => {
        await result.current.refresh(42);
      });
      expect(getContactFieldValues).toHaveBeenCalledWith(42);

      const second = renderHook(() => useContactFieldValues(1));
      await act(async () => {
        await second.result.current.refresh(99);
      });
      expect(getContactFieldValues).toHaveBeenLastCalledWith(99);
    });

    test('a failed refresh sets the error, notifies with the current notifier, and logs', async () => {
      vi.mocked(getContactFieldValues).mockRejectedValue(new UserFacingError('gone'));
      const showError = vi.fn();
      const { result } = renderHook(() => useContactFieldValues(1, { showError }));
      await act(async () => {
        await result.current.refresh();
      });
      expect(result.current.error).toBe('gone');
      expect(result.current.loading).toBe(false);
      expect(showError).toHaveBeenCalledWith('gone');
      // Logged once by the error-string formatter and once by the notifier path.
      expect(
        vi
          .mocked(console.error)
          .mock.calls.filter((c) => c[0] === '[fetching custom field values] Error:'),
      ).toHaveLength(2);

      // The next refresh clears the stale error while in flight.
      const d = deferred<never[]>();
      vi.mocked(getContactFieldValues).mockReturnValueOnce(d.promise as never);
      act(() => {
        void result.current.refresh();
      });
      await waitFor(() => expect(result.current.loading).toBe(true));
      expect(result.current.error).toBeNull();
      await act(async () => {
        d.resolve([]);
      });
    });

    test('refresh and save follow the contact id when it changes', async () => {
      vi.mocked(getContactFieldValues).mockResolvedValue([]);
      vi.mocked(replaceContactFieldValues).mockResolvedValue([]);
      const { result, rerender } = renderHook(({ id }) => useContactFieldValues(id), {
        initialProps: { id: 1 },
      });
      rerender({ id: 2 });
      await act(async () => {
        await result.current.refresh();
        await result.current.save('d1', 'x');
      });
      expect(getContactFieldValues).toHaveBeenLastCalledWith(2);
      expect(replaceContactFieldValues).toHaveBeenLastCalledWith(2, [
        { field_definition_id: 'd1', value: 'x' },
      ]);
    });

    test('valuesByDefinition tracks later changes to the values', async () => {
      vi.mocked(replaceContactFieldValues)
        .mockResolvedValueOnce([fv('d1', 'one')] as never)
        .mockResolvedValueOnce([fv('d1', 'two')] as never);
      const { result } = renderHook(() => useContactFieldValues(1));
      // A save needs the values loaded first (#4372).
      await act(() => result.current.refresh());
      await act(async () => {
        await result.current.save('d1', 'one');
      });
      expect(result.current.valuesByDefinition.get('d1')).toBe('one');
      await act(async () => {
        await result.current.save('d1', 'two');
      });
      expect(replaceContactFieldValues).toHaveBeenLastCalledWith(1, [
        { field_definition_id: 'd1', value: 'two' },
      ]);
      expect(result.current.valuesByDefinition.get('d1')).toBe('two');
    });

    test('save without a contact id is a no-op', async () => {
      const { result } = renderHook(() => useContactFieldValues(undefined));
      await act(async () => {
        await result.current.save('d1', 'x');
      });
      expect(replaceContactFieldValues).not.toHaveBeenCalled();
    });

    test('save replaces the values and stores the server response', async () => {
      vi.mocked(replaceContactFieldValues).mockResolvedValue([fv('d1', 'saved')] as never);
      const { result } = renderHook(() => useContactFieldValues(3));
      // A save needs the values loaded first (#4372).
      await act(() => result.current.refresh());
      await act(async () => {
        await result.current.save('d1', 'saved');
      });
      expect(replaceContactFieldValues).toHaveBeenCalledWith(3, [
        { field_definition_id: 'd1', value: 'saved' },
      ]);
      expect(result.current.valuesByDefinition.get('d1')).toBe('saved');
    });

    test('a failed save notifies, logs, and rethrows without touching the values', async () => {
      vi.mocked(replaceContactFieldValues).mockRejectedValue(new UserFacingError('rejected'));
      const showError = vi.fn();
      const { result } = renderHook(() => useContactFieldValues(3, { showError }));
      // A save needs the values loaded first (#4372).
      await act(() => result.current.refresh());
      await act(async () => {
        await expect(result.current.save('d1', 'x')).rejects.toThrow('rejected');
      });
      expect(showError).toHaveBeenCalledWith('rejected');
      expect(console.error).toHaveBeenCalledWith(
        '[saving custom field values] Error:',
        expect.anything(),
      );
      expect(result.current.values).toEqual([]);
    });
  });
});

describe('useContactFieldValues loaded state', () => {
  const stored = {
    id: 1,
    field_definition_id: 'a',
    entity_id: 'uid',
    value: 'x',
    created_at: '',
    updated_at: '',
  };
  beforeEach(() => {
    vi.clearAllMocks();
    silenceAppConsoleErrors();
  });
  afterEach(() => vi.restoreAllMocks());

  test('is false until a load succeeds and survives a later failed reload', async () => {
    vi.mocked(getContactFieldValues)
      .mockRejectedValueOnce(new Error('down'))
      .mockResolvedValueOnce([stored])
      .mockRejectedValueOnce(new Error('down'));
    const { result } = renderHook(() => useContactFieldValues(1));
    expect(result.current.loaded).toBe(false);
    await act(() => result.current.refresh());
    expect(result.current.loaded).toBe(false);
    await act(() => result.current.refresh());
    expect(result.current.loaded).toBe(true);
    await act(() => result.current.refresh());
    expect(result.current.loaded).toBe(true);
    expect(result.current.values).toEqual([stored]);
  });

  test("is false again for another contact and hides the previous contact's values", async () => {
    vi.mocked(getContactFieldValues).mockResolvedValue([stored]);
    const { result, rerender } = renderHook(({ id }) => useContactFieldValues(id), {
      initialProps: { id: 1 },
    });
    await act(() => result.current.refresh());
    rerender({ id: 2 });
    expect(result.current.loaded).toBe(false);
    expect(result.current.values).toEqual([]);
    await act(() => result.current.refresh());
    expect(result.current.loaded).toBe(true);
  });

  test('a late response for the previous contact does not replace the current one', async () => {
    const slow = deferred<(typeof stored)[]>();
    vi.mocked(getContactFieldValues)
      .mockReturnValueOnce(slow.promise)
      .mockResolvedValueOnce([{ ...stored, value: 'two' }]);
    const { result, rerender } = renderHook(({ id }) => useContactFieldValues(id), {
      initialProps: { id: 1 },
    });
    let first!: Promise<void>;
    act(() => {
      first = result.current.refresh();
    });
    rerender({ id: 2 });
    await act(() => result.current.refresh());
    await act(async () => {
      slow.resolve([stored]);
      await first;
    });
    expect(result.current.loaded).toBe(true);
    expect(result.current.valuesByDefinition.get('a')).toBe('two');
  });
});

// Every state change belongs to the newest request only (issue #4437).
describe('useContactFieldValues with overlapping loads', () => {
  const stored = (value: string, definitionId = 'a') => ({
    id: 1,
    field_definition_id: definitionId,
    entity_id: 'uid',
    value,
    created_at: '',
    updated_at: '',
  });
  type Values = ReturnType<typeof stored>[];

  beforeEach(() => {
    vi.clearAllMocks();
    silenceAppConsoleErrors();
  });
  afterEach(() => vi.restoreAllMocks());

  // Contact 1 is displayed and its load is still pending.
  function startContactOne() {
    const one = deferred<Values>();
    const two = deferred<Values>();
    vi.mocked(getContactFieldValues).mockImplementation((id) =>
      id === 1 ? one.promise : two.promise,
    );
    const showError = vi.fn();
    const hook = renderHook(
      ({ id }: { id: number | undefined }) => useContactFieldValues(id, { showError }),
      { initialProps: { id: 1 } as { id: number | undefined } },
    );
    act(() => {
      void hook.result.current.refresh();
    });
    expect(hook.result.current.loading).toBe(true);
    return { ...hook, one, two, showError };
  }

  // Then contact 2 is opened and its load is pending too.
  function switchToContactTwo() {
    const hook = startContactOne();
    hook.rerender({ id: 2 });
    act(() => {
      void hook.result.current.refresh();
    });
    expect(hook.result.current.loading).toBe(true);
    return hook;
  }

  function expectNothingReported(showError: ReturnType<typeof vi.fn>) {
    expect(showError).not.toHaveBeenCalled();
    expect(console.error).not.toHaveBeenCalledWith(
      '[fetching custom field values] Error:',
      expect.anything(),
    );
  }

  test('a late failure for the previous contact is ignored while the current one loads', async () => {
    const { result, one, two, showError } = switchToContactTwo();

    await act(async () => one.reject(new UserFacingError('contact 1 failed')));
    expect(result.current.loading).toBe(true);
    expect(result.current.error).toBeNull();
    expectNothingReported(showError);

    await act(async () => two.resolve([stored('two')]));
    expect(result.current.loading).toBe(false);
    expect(result.current.loaded).toBe(true);
    expect(result.current.error).toBeNull();
    expect(result.current.valuesByDefinition.get('a')).toBe('two');
  });

  test('a late success for the previous contact does not end loading for the current one', async () => {
    const { result, one, two } = switchToContactTwo();

    await act(async () => one.resolve([stored('one')]));
    expect(result.current.loading).toBe(true);
    expect(result.current.loaded).toBe(false);
    expect(result.current.values).toEqual([]);

    await act(async () => two.resolve([stored('two')]));
    expect(result.current.loading).toBe(false);
    expect(result.current.valuesByDefinition.get('a')).toBe('two');
  });

  test('a late failure for the previous contact is ignored after the current one has loaded', async () => {
    const { result, one, two, showError } = switchToContactTwo();

    await act(async () => two.resolve([stored('two')]));
    await act(async () => one.reject(new UserFacingError('contact 1 failed')));
    expect(result.current.error).toBeNull();
    expect(result.current.loading).toBe(false);
    expect(result.current.valuesByDefinition.get('a')).toBe('two');
    expectNothingReported(showError);
  });

  test("a late failure for the previous contact does not replace the current contact's error", async () => {
    const { result, one, two, showError } = switchToContactTwo();

    await act(async () => two.reject(new UserFacingError('contact 2 failed')));
    await act(async () => one.reject(new UserFacingError('contact 1 failed')));
    expect(result.current.error).toBe('contact 2 failed');
    expect(showError.mock.calls).toEqual([['contact 2 failed']]);
  });

  test('a failure after the contact id becomes undefined is ignored and loading ends', async () => {
    const { result, rerender, one, showError } = startContactOne();
    rerender({ id: undefined });

    await act(async () => one.reject(new UserFacingError('contact 1 failed')));
    expect(result.current.error).toBeNull();
    expect(result.current.loading).toBe(false);
    expectNothingReported(showError);
  });

  test('a failure after unmount is not reported', async () => {
    const { unmount, one, showError } = startContactOne();
    unmount();

    await act(async () => one.reject(new UserFacingError('contact 1 failed')));
    expectNothingReported(showError);
  });

  // ContactDetailPage starts each load with an override id before the new
  // record has rendered, so the hook's own id becomes 2 mid-request.
  test.each([
    ['undefined', undefined],
    ['another contact', 1],
  ])(
    'a load started with an override id survives the contact id changing from %s',
    async (_label, before) => {
      const two = deferred<Values>();
      vi.mocked(getContactFieldValues).mockReturnValue(two.promise);
      const { result, rerender } = renderHook(
        ({ id }: { id: number | undefined }) => useContactFieldValues(id),
        { initialProps: { id: before } as { id: number | undefined } },
      );
      act(() => {
        void result.current.refresh(2);
      });
      rerender({ id: 2 });
      expect(result.current.loading).toBe(true);

      await act(async () => two.resolve([stored('two')]));
      expect(result.current.loading).toBe(false);
      expect(result.current.loaded).toBe(true);
      expect(result.current.valuesByDefinition.get('a')).toBe('two');
    },
  );

  test("a late success still records the previous contact's confirmed values for its next save", async () => {
    const { result, rerender, one, two } = switchToContactTwo();
    await act(async () => two.resolve([stored('two')]));
    await act(async () => one.resolve([stored('one')]));

    rerender({ id: 1 });
    await act(() => result.current.save('b', 'new'));
    expect(replaceContactFieldValues).toHaveBeenCalledWith(1, [
      { field_definition_id: 'a', value: 'one' },
      { field_definition_id: 'b', value: 'new' },
    ]);
  });
});
