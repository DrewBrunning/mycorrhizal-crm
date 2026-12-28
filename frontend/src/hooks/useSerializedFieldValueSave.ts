import { useCallback, useRef } from 'react';
import type { FieldValue, FieldValueInput } from '../api/fieldDefinitions';
import { fieldValueInputsWith } from '../utils/contactDetailPayloads';

export type FieldValueSaveScope = string | number | undefined;

// useSerializedFieldValueSave serialises full-replace custom-field saves for
// one record (issue #4116). Each request is built when it STARTS from the last
// values the server confirmed, held in a ref, not from a render-time map:
// - saves run one after another, in click order;
// - a successful response replaces that record's confirmed values and updates
//   the owning page only when it is still the displayed record;
// - a failed save leaves the confirmed values untouched so the next save still
//   carries every previously saved value, and the failed row keeps its draft;
// - with no confirmed values for the record, the save rejects: the request is a
//   full replace, so a payload built from nothing would delete the stored
//   values (issue #4372).
export function useSerializedFieldValueSave<Scope extends FieldValueSaveScope>(
  scope: Scope,
  replaceValues: (
    scope: Exclude<Scope, undefined>,
    inputs: FieldValueInput[],
  ) => Promise<FieldValue[]>,
  onSaved: (values: FieldValue[]) => void,
) {
  const confirmedByScopeRef = useRef(new Map<FieldValueSaveScope, Map<string, unknown>>());
  const tailRef = useRef<Promise<void>>(Promise.resolve());
  const scopeRef = useRef<Scope>(scope);
  scopeRef.current = scope;

  const syncValues = useCallback(
    (values: FieldValue[], forScope: FieldValueSaveScope = scopeRef.current) => {
      confirmedByScopeRef.current.set(
        forScope,
        new Map(values.map((entry) => [entry.field_definition_id, entry.value])),
      );
    },
    [],
  );

  const saveValue = useCallback(
    (definitionId: string, value: unknown): Promise<void> => {
      const targetScope = scope;
      const run = async () => {
        if (targetScope === undefined) return;
        const scopedTarget = targetScope as Exclude<Scope, undefined>;
        const confirmed = confirmedByScopeRef.current.get(targetScope);
        if (!confirmed) throw new Error('custom field values are not loaded');
        const values = await replaceValues(
          scopedTarget,
          fieldValueInputsWith(confirmed, definitionId, value),
        );
        confirmedByScopeRef.current.set(
          targetScope,
          new Map(values.map((entry) => [entry.field_definition_id, entry.value])),
        );
        if (scopeRef.current === targetScope) onSaved(values);
      };
      const result = tailRef.current.then(run, run);
      tailRef.current = result.then(
        () => undefined,
        () => undefined,
      );
      return result;
    },
    [scope, replaceValues, onSaved],
  );

  return { saveValue, syncValues };
}
