// Custom field v2 API calls -- T6/T7 (T6,
// 12-T7-custom-fields-frontend.md). Mirrors backend/models/field_definition.go
// and dtos.go's FieldDefinitionInput/ContactFieldValuesInput by hand -- no
// dynamic schema endpoint exists anywhere in this codebase, so the type token
// list MUST be kept in sync with the backend's `oneof` validators manually.
import { API_BASE_URL, apiFetch, getAuthHeaders, parseErrorResponse } from './client';

// Closed FieldDefinition.Type set, mirroring backend/models/field_definition.go's
// FieldType* constants exactly.
export type FieldType =
  | 'string'
  | 'text'
  | 'number'
  | 'boolean'
  | 'date'
  | 'datetime'
  | 'uri'
  | 'email'
  | 'phone'
  | 'enum';

export type FieldDefinitionTarget = 'contact' | 'organisation' | 'place' | 'pet';
export type FieldSensitivity = 'normal' | 'private' | 'secret';

// The complete FieldType token set, mirrored by hand from the backend's
// `oneof=string text number boolean date datetime uri email phone enum`
// validator (see the file-header note about manual sync).
export const FIELD_TYPES: FieldType[] = [
  'string',
  'text',
  'number',
  'boolean',
  'date',
  'datetime',
  'uri',
  'email',
  'phone',
  'enum',
];

export interface FieldConstraints {
  min?: number | null;
  max?: number | null;
  maxLength?: number | null;
  pattern?: string;
  values?: string[];
  multi?: boolean;
}

export interface FieldDefinition {
  id: string;
  label: string;
  key: string;
  target: FieldDefinitionTarget;
  type: FieldType;
  constraints?: FieldConstraints;
  // "internal-only" (default) or "vcard:X-<NAME>" -- see the backend's
  // validateFieldDefinitionProjection.
  projection: string;
  sensitivity: FieldSensitivity;
  // The user's display order for this definition (issue #1210). Always
  // present on the wire; the list endpoint returns rows ordered by it.
  position: number;
  // Optional display-only group label (issue #1730); "" means ungrouped.
  // Always present on the wire.
  group: string;
  // ADR 0046 lifecycle marker: absent/null while active, a timestamp when
  // retired. Retiring keeps the definition and its values.
  retired_at?: string | null;
  created_at: string;
  updated_at: string;
}

export interface FieldDefinitionInput {
  label: string;
  key: string;
  target?: FieldDefinitionTarget;
  type: FieldType;
  constraints?: FieldConstraints;
  projection?: string;
  sensitivity?: FieldSensitivity;
  // Omitted on update keeps the current group; "" clears it. Max 100 chars.
  group?: string;
}

// FieldValue.value is the raw JSON payload: a scalar definition holds
// a bare value (string/number/boolean), a Multi definition holds an array.
export interface FieldValue {
  id: number;
  field_definition_id: string;
  entity_id: string;
  value: unknown;
  created_at: string;
  updated_at: string;
}

export interface FieldValueInput {
  field_definition_id: string;
  value: unknown;
}

export interface FieldDefinitionsResponse {
  field_definitions: FieldDefinition[];
  total: number;
  // T17 cursor pagination: opaque resume token; empty when there are no more rows.
  next_cursor: string;
  limit: number;
}

export interface GetFieldDefinitionsOptions {
  // Settings -> Custom fields opts in to retired rows (ADR 0046 decision 6).
  // Every other caller leaves it off and gets active definitions only.
  includeRetired?: boolean;
}

export async function getFieldDefinitions(
  limit = 100,
  options: GetFieldDefinitionsOptions = {},
): Promise<FieldDefinitionsResponse> {
  const queryParams = new URLSearchParams({ limit: limit.toString() });
  if (options.includeRetired) queryParams.set('include_retired', 'true');
  const response = await apiFetch(`${API_BASE_URL}/field-definitions?${queryParams.toString()}`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const body: FieldDefinitionsResponse = await response.json();
  if (options.includeRetired) return body;
  // The server already omits retired rows by default; filtering again keeps a
  // form or picker active-only even if a stale/proxied response includes one.
  return {
    ...body,
    field_definitions: (body.field_definitions || []).filter((d) => !d.retired_at),
  };
}

export async function createFieldDefinition(input: FieldDefinitionInput): Promise<FieldDefinition> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.field_definition;
}

export async function updateFieldDefinition(
  id: string,
  input: FieldDefinitionInput,
): Promise<FieldDefinition> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/${id}`, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  return response.json();
}

// DELETE /field-definitions/:id RETIRES the definition (ADR 0046 decision 3):
// the definition and every value are kept and it can be restored or purged.
export async function retireFieldDefinition(id: string): Promise<void> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/${id}`, {
    method: 'DELETE',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
}

// Clears retired_at; the values reappear unchanged and the definition goes to
// the end of the active display order.
export async function restoreFieldDefinition(id: string): Promise<FieldDefinition> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/${id}/restore`, {
    method: 'POST',
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.field_definition;
}

// Permanently deletes a RETIRED definition and its values. `confirmKey` must
// echo the definition's machine key or the server answers 400. Resolves to the
// number of values destroyed.
export async function purgeFieldDefinition(id: string, confirmKey: string): Promise<number> {
  const query = new URLSearchParams({ confirm: confirmKey });
  const response = await apiFetch(
    `${API_BASE_URL}/field-definitions/${id}/purge?${query.toString()}`,
    { method: 'DELETE', headers: getAuthHeaders() },
  );
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return Number(result.values_deleted ?? 0);
}

// ADR 0046 decision 2: the breaking-change path. `mapping` keys are the old
// value's string form (strings unquoted, other scalars as JSON text); values
// are the raw JSON to write under the new definition. A value absent from the
// mapping is attempted unchanged.
export interface FieldDefinitionMigrationInput {
  new_definition: FieldDefinitionInput;
  mapping?: Record<string, unknown>;
}

// Read-only preview: counts, reason buckets and bounded entity-id samples
// only -- the server never returns stored values.
export interface FieldDefinitionMigrationPreview {
  total_values: number;
  migrated: number;
  dropped: number;
  drop_reasons: Record<string, number>;
  sample_migrated_entity_ids: string[];
  sample_dropped_entity_ids: string[];
}

export interface FieldDefinitionMigrationResult {
  new_definition: FieldDefinition;
  migrated: number;
  dropped: number;
  drop_reasons: Record<string, number>;
}

// Writes nothing.
export async function previewFieldDefinitionMigration(
  id: string,
  input: FieldDefinitionMigrationInput,
): Promise<FieldDefinitionMigrationPreview> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/${id}/migrate/preview`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.migration_preview;
}

// Creates the new definition and writes the mapped values in ONE server
// transaction; the old definition is left untouched (retire it separately).
export async function migrateFieldDefinitionValues(
  id: string,
  input: FieldDefinitionMigrationInput,
): Promise<FieldDefinitionMigrationResult> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/${id}/migrate`, {
    method: 'POST',
    headers: getAuthHeaders(),
    body: JSON.stringify(input),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.migration;
}

// order is the caller's full set of FieldDefinition IDs in the desired
// display order; the backend rejects anything but a complete, owned,
// duplicate-free set (issue #1210).
export async function reorderFieldDefinitions(order: string[]): Promise<FieldDefinition[]> {
  const response = await apiFetch(`${API_BASE_URL}/field-definitions/reorder`, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify({ order }),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const result = await response.json();
  return result.field_definitions || [];
}

export async function getContactFieldValues(contactId: string | number): Promise<FieldValue[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${contactId}/field-values`, {
    headers: getAuthHeaders(),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const data = await response.json();
  return data.field_values || [];
}

// replaceContactFieldValues is full-replace: the payload is the complete
// desired value set for the contact, and values for definitions not present
// are deleted server-side (matching the contact PUT full-overwrite contract).
export async function replaceContactFieldValues(
  contactId: string | number,
  fieldValues: FieldValueInput[],
): Promise<FieldValue[]> {
  const response = await apiFetch(`${API_BASE_URL}/contacts/${contactId}/field-values`, {
    method: 'PUT',
    headers: getAuthHeaders(),
    body: JSON.stringify({ field_values: fieldValues }),
  });
  if (!response.ok) throw await parseErrorResponse(response);
  const data = await response.json();
  return data.field_values || [];
}

// ---------------------------------------------------------------------------
// Wire <-> editor helpers. The editor state is deliberately string-based
// everywhere except boolean (so inputs stay controlled text boxes) and multi
// (an add/remove list of the scalar editor). These serialize/deserialize to
// the wire JSON shape the backend validates.
// ---------------------------------------------------------------------------

export function isMulti(def: FieldDefinition): boolean {
  return !!def.constraints?.multi;
}

// The value type a definition's FieldValue.value carries on the wire.
// `undefined` is the editor's "not set" state, used for an optional boolean
// that has no stored answer yet: `false` is a real answer and must never stand
// in for "untouched" (monicahq/monica#8050).
export type ScalarEditorValue = string | boolean | undefined;
export type FieldValueEditorState = ScalarEditorValue | ScalarEditorValue[];

export function emptyEditorValue(def: FieldDefinition): FieldValueEditorState {
  if (isMulti(def)) return [];
  if (def.type === 'boolean') return undefined;
  return '';
}

// A value is "unset" when the user hasn't typed anything -- callers filter
// these out before submitting so a blank row never becomes a stored value.
// Boolean false is a real value and is never filtered; only `undefined`
// (never touched) is.
export function isEditorValueEmpty(def: FieldDefinition, editor: FieldValueEditorState): boolean {
  if (isMulti(def)) {
    if (!Array.isArray(editor)) return true;
    return editor.length === 0 || editor.every((el) => el === '' || el === undefined);
  }
  if (def.type === 'boolean') return editor !== true && editor !== false;
  return editor === '' || editor === undefined;
}

// Deserialize a wire value into the editor state.
export function wireToEditorValue(def: FieldDefinition, value: unknown): FieldValueEditorState {
  if (isMulti(def)) {
    if (!Array.isArray(value)) return [];
    return value.map((el) => (def.type === 'boolean' ? el === true : scalarWireToString(el)));
  }
  if (def.type === 'boolean') return typeof value === 'boolean' ? value : undefined;
  return scalarWireToString(value);
}

// Serialize the editor state into the wire JSON value.
export function editorToWireValue(def: FieldDefinition, editor: FieldValueEditorState): unknown {
  if (isMulti(def)) {
    const list = Array.isArray(editor) ? editor : [];
    return list.filter((el) => el !== undefined).map((el) => scalarEditorToWire(def, el));
  }
  return scalarEditorToWire(def, Array.isArray(editor) ? undefined : editor);
}

// Human-readable rendering of a wire value (used by the read-only display in
// ContactInformation). Multi fields join with "; ", matching the CSV export's
// own separator.
export function fieldValueToDisplay(def: FieldDefinition, value: unknown): string {
  if (isMulti(def)) {
    if (!Array.isArray(value)) return '';
    return value.map(scalarWireToString).filter(Boolean).join('; ');
  }
  if (def.type === 'boolean') return value === true ? 'true' : value === false ? 'false' : '';
  return scalarWireToString(value);
}

function scalarEditorToWire(def: FieldDefinition, editor: ScalarEditorValue): unknown {
  switch (def.type) {
    case 'number': {
      const n = Number(String(editor));
      return Number.isNaN(n) ? null : n;
    }
    case 'boolean':
      return editor === true;
    default:
      return String(editor);
  }
}

function scalarWireToString(value: unknown): string {
  if (value === null || value === undefined) return '';
  if (typeof value === 'boolean') return value ? 'true' : 'false';
  return String(value);
}
