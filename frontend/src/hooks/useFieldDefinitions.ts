import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  createFieldDefinition,
  type FieldDefinition,
  type FieldDefinitionInput,
  type FieldValue,
  type FieldValueInput,
  getContactFieldValues,
  getFieldDefinitions,
  purgeFieldDefinition,
  reorderFieldDefinitions,
  replaceContactFieldValues,
  restoreFieldDefinition,
  retireFieldDefinition,
  updateFieldDefinition,
} from '../api/fieldDefinitions';
import { type ErrorNotifier, handleError, handleFetchError } from '../utils/errorHandler';
import { useSerializedFieldValueSave } from './useSerializedFieldValueSave';

export interface UseFieldDefinitionsOptions {
  // Only the Settings manager sets this (ADR 0046 decision 6): it also needs
  // the retired rows, exposed separately as `retiredDefinitions`. Forms and
  // pickers leave it off, so `definitions` is always the ACTIVE set.
  includeRetired?: boolean;
}

// useFieldDefinitions drives the definition-management surface (the settings
// page's create/edit/retire/restore/purge) AND supplies every contact-facing
// view with the active definition list it needs to render typed editors.
// Definitions are per-user and few in number, so they are fetched once and
// cached in state.
export function useFieldDefinitions(
  notifier?: ErrorNotifier,
  { includeRetired = false }: UseFieldDefinitionsOptions = {},
) {
  const [definitions, setDefinitions] = useState<FieldDefinition[]>([]);
  const [retiredDefinitions, setRetiredDefinitions] = useState<FieldDefinition[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const refresh = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const response = await getFieldDefinitions(100, { includeRetired });
      const all = response.field_definitions || [];
      setDefinitions(all.filter((d) => !d.retired_at));
      setRetiredDefinitions(all.filter((d) => !!d.retired_at));
    } catch (err) {
      setError(handleFetchError(err, 'fetching custom field definitions'));
    } finally {
      setLoading(false);
    }
  }, [includeRetired]);

  const handleCreate = useCallback(
    async (input: FieldDefinitionInput) => {
      try {
        await createFieldDefinition(input);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'creating custom field' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleUpdate = useCallback(
    async (id: string, input: FieldDefinitionInput) => {
      try {
        await updateFieldDefinition(id, input);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'updating custom field' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  // DELETE /field-definitions/:id retires (ADR 0046): values are kept.
  const handleRetire = useCallback(
    async (id: string) => {
      try {
        await retireFieldDefinition(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'retiring custom field' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  const handleRestore = useCallback(
    async (id: string) => {
      try {
        await restoreFieldDefinition(id);
        await refresh();
      } catch (err) {
        handleError(err, { operation: 'restoring custom field' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  // Resolves to the number of values the purge destroyed.
  const handlePurge = useCallback(
    async (id: string, confirmKey: string) => {
      try {
        const count = await purgeFieldDefinition(id, confirmKey);
        await refresh();
        return count;
      } catch (err) {
        handleError(err, { operation: 'purging custom field' }, notifier);
        throw err;
      }
    },
    [refresh, notifier],
  );

  // Swaps the given definition with its immediate neighbor (direction -1 =
  // up, +1 = down) and persists the full resulting order in one call (issue
  // #1210). Field definitions have no category grouping, so this is a straight
  // adjacent swap across the whole list. No drag-and-drop library exists in
  // this repo, and the LinkFieldType settings use the same up/down pattern.
  const handleMove = useCallback(
    async (id: string, direction: -1 | 1) => {
      const ids = definitions.map((d) => d.id);
      const index = ids.indexOf(id);
      if (index === -1) return;
      const swapIndex = index + direction;
      if (swapIndex < 0 || swapIndex >= ids.length) return;
      [ids[index], ids[swapIndex]] = [ids[swapIndex], ids[index]];

      try {
        setDefinitions(await reorderFieldDefinitions(ids));
      } catch (err) {
        handleError(err, { operation: 'reordering custom fields' }, notifier);
        throw err;
      }
    },
    [definitions, notifier],
  );

  return {
    definitions,
    retiredDefinitions,
    loading,
    error,
    refresh,
    handleCreate,
    handleUpdate,
    handleRetire,
    handleRestore,
    handlePurge,
    handleMove,
  };
}

// useContactFieldValues loads and (full-)replaces one contact's FieldValues.
// contactId is the numeric contact ID the nested /contacts/:id/field-values
// routes use; a value for a definition the contact has none of is absent from
// valuesByDefinition rather than present with a null value. `loaded` is true
// once a GET for the current contact has succeeded; until then there are no
// values and the caller must not offer editing (issue #4372).
export function useContactFieldValues(
  contactId: string | number | undefined,
  notifier?: ErrorNotifier,
) {
  const [storedValues, setValues] = useState<FieldValue[]>([]);
  // The contact storedValues belong to, kept as a string so a numeric and a
  // string id compare equal.
  const [loadedId, setLoadedId] = useState<string>();
  const latestRequestRef = useRef(0);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Held in a ref rather than a dependency: every caller passes the notifier as
  // an inline `{ showError }` object literal, so it is a fresh identity on
  // every render even though showError itself is a stable useCallback. With it
  // in the dep arrays below, `refresh` changed identity on every render --
  // and ContactDetailPage's main fetch effect lists `refresh` as a dependency
  // while its body calls setRecord/setNotes/setActivities, so the effect
  // re-ran on every render and its own setState calls rendered again. That
  // closed an unconditional render->fetch loop: ~600 API requests during a
  // single 1.3s e2e test, sustained at 220-700 req/s until the page unmounted,
  // which starved unrelated in-flight saves behind the browser's 6-connection
  // pool. The ref keeps the latest notifier without making the callbacks
  // churn. Pinned by useFieldDefinitions.test.ts and by an e2e request-count
  // guard in e2e/contactDetailLayout.spec.ts.
  const notifierRef = useRef(notifier);
  notifierRef.current = notifier;

  // Shared with EntityDetailPage: full-replace saves are serialised and each
  // payload is built when its request starts from the last server-confirmed
  // values, not from a render-time map (issue #4116).
  const replaceValues = useCallback(async (id: string | number, fieldValues: FieldValueInput[]) => {
    try {
      return await replaceContactFieldValues(id, fieldValues);
    } catch (err) {
      handleError(err, { operation: 'saving custom field values' }, notifierRef.current);
      throw err;
    }
  }, []);
  const { saveValue: save, syncValues } = useSerializedFieldValueSave(
    contactId,
    replaceValues,
    setValues,
  );

  // Losing the contact or unmounting cancels any in-flight load: its response
  // is ignored, and with its finally skipped, loading is ended here. A change to
  // another id does not, because ContactDetailPage calls refresh(rec.id) before
  // that record renders (issue #4437).
  useEffect(() => {
    if (contactId !== undefined) return;
    latestRequestRef.current++;
    setLoading(false);
  }, [contactId]);
  useEffect(
    () => () => {
      latestRequestRef.current++;
    },
    [],
  );

  // Accepts an optional override id so the very first load (before the
  // caller's record is resolved via state) can pass the freshly-fetched id
  // directly -- the same pattern refreshRelationshipEdges uses for its
  // overrideUid parameter, for the same reason.
  const refresh = useCallback(
    async (overrideId?: string | number) => {
      const id = overrideId ?? contactId;
      if (id === undefined) return;
      const request = ++latestRequestRef.current;
      setLoading(true);
      setError(null);
      try {
        const fetched = await getContactFieldValues(id);
        syncValues(fetched, id);
        // Only the latest request may touch the hook's state or report a failure.
        if (request !== latestRequestRef.current) return;
        setValues(fetched);
        setLoadedId(String(id));
      } catch (err) {
        if (request !== latestRequestRef.current) return;
        const msg = handleFetchError(err, 'fetching custom field values');
        setError(msg);
        handleError(err, { operation: 'fetching custom field values' }, notifierRef.current);
      } finally {
        if (request === latestRequestRef.current) setLoading(false);
      }
    },
    [contactId, syncValues],
  );

  const loaded = contactId !== undefined && loadedId === String(contactId);
  const values = useMemo(() => (loaded ? storedValues : []), [loaded, storedValues]);

  const valuesByDefinition = useMemo(() => {
    const map = new Map<string, unknown>();
    for (const v of values) map.set(v.field_definition_id, v.value);
    return map;
  }, [values]);

  return {
    values,
    valuesByDefinition,
    loaded,
    loading,
    error,
    refresh,
    save,
  };
}
