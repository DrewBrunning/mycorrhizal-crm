// Helpers for the custom-field migration UI (ADR 0046 decision 2, #3376).
import { ApiError } from '../api/client';
import type { FieldDefinitionInput } from '../api/fieldDefinitions';

export const REASON_SHAPE_IMMUTABLE = 'contact_field_definition_shape_immutable';
export const REASON_CONSTRAINTS_INCOMPATIBLE = 'contact_field_definition_constraints_incompatible';

// The server already bounds the sample (5); the UI re-bounds it so a proxied or
// future larger payload can never flood the dialog.
export const MAX_SAMPLE_IDS = 5;

export interface GuardedEditRefusal {
  reasonCode: string;
  // Incompatible (or, for a shape change, existing) value count; 0 when the
  // server did not report one.
  count: number;
  // Bounded sample of affected entity ids -- never the stored values.
  entityIds: string[];
}

// Recognises the two refusals a guarded edit can produce (type/multi change,
// narrowing constraints) and extracts their reporting details. Returns null
// for any other error so the caller keeps its generic message.
export function parseGuardedEditRefusal(err: unknown): GuardedEditRefusal | null {
  if (!(err instanceof ApiError)) return null;
  if (
    err.reasonCode !== REASON_SHAPE_IMMUTABLE &&
    err.reasonCode !== REASON_CONSTRAINTS_INCOMPATIBLE
  ) {
    return null;
  }
  // ApiError types details as strings, but the server sends numbers and arrays.
  const details = (err.details ?? {}) as unknown as Record<string, unknown>;
  const rawCount =
    err.reasonCode === REASON_SHAPE_IMMUTABLE ? details.value_count : details.incompatible_count;
  const ids = Array.isArray(details.incompatible_entity_ids) ? details.incompatible_entity_ids : [];
  return {
    reasonCode: err.reasonCode,
    // The reason params also carry `count` for the incompatible refusal.
    count:
      typeof rawCount === 'number'
        ? rawCount
        : typeof err.reasonParams?.count === 'number'
          ? err.reasonParams.count
          : 0,
    entityIds: ids.filter((id): id is string => typeof id === 'string').slice(0, MAX_SAMPLE_IDS),
  };
}

export interface MappingRow {
  id: number;
  from: string;
  to: string;
}

// Builds the wire `mapping` from the editor rows. Rows with a blank source are
// ignored. The target text is coerced to the new definition's value type so a
// number/boolean field receives a JSON number/boolean (a multi field an array);
// anything that cannot be coerced is sent as text and the server's preview
// reports it as dropped rather than the UI guessing.
export function buildMigrationMapping(
  rows: MappingRow[],
  newDefinition: FieldDefinitionInput,
): Record<string, unknown> {
  const mapping: Record<string, unknown> = {};
  for (const row of rows) {
    if (row.from.trim() === '') continue;
    mapping[row.from] = coerce(row.to, newDefinition);
  }
  return mapping;
}

function coerce(text: string, def: FieldDefinitionInput): unknown {
  let value: unknown = text;
  if (def.type === 'number' && text.trim() !== '' && !Number.isNaN(Number(text))) {
    value = Number(text);
  } else if (def.type === 'boolean' && (text === 'true' || text === 'false')) {
    value = text === 'true';
  }
  return def.constraints?.multi ? [value] : value;
}

// A starting key for the new definition: old key plus a version suffix.
export function suggestMigrationKey(oldKey: string): string {
  const match = /^(.*)_v(\d+)$/.exec(oldKey);
  if (match) return `${match[1]}_v${Number(match[2]) + 1}`;
  return `${oldKey}_v2`;
}
