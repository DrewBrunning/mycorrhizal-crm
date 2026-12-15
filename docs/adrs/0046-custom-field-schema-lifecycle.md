# ADR 0046: Custom-field schema lifecycle — retire, guarded edits, and no silent data loss

- **Status:** accepted — shipped in v1.9.0 (#3150; retire state, guarded edits and the audit vocabulary landed with #3343 / PR #3364).
- **Date:** 2026-12-07
- **Decides:** issue #3150. Folds in #3151 (target extension).
- **Related:** ADR 0001 (neutral hub-and-spoke contact model), ADR 0004 (soft vs hard delete),
  ADR 0005 (operational event model), ADR 0006 (revision tokens), ADR 0012 (canonical database
  invariants), ADR 0016 (Unicode normalization), ADR 0035 (service boundary and cascade registry),
  ADR 0038 (error reason codes), ADR 0043 (reusable entities), `docs/data-model.md`, issue #3166.
- **Supersedes:** the in-place type/constraint update and hard-delete behaviour described in
  `backend/controllers/field_definition_controller.go`.

## Context

Custom fields are the user's escape hatch for data the standards do not define. The schema half is
`FieldDefinition`; the data half is `FieldValue`, keyed by `(field_definition_id, entity_id)` and
owned by `user_id`. Values are stored as JSON in `field_values.value`; the field definition carries
the type, constraints, sensitivity, projection, target, display position and group.

Today the lifecycle is controller-owned and destructive:

- `field_values.field_definition_id` is `ON DELETE CASCADE` in the initial schema
  (`backend/database/migrations/000001_initial_schema.up.sql`). `DeleteFieldDefinition` hard-deletes
  the definition, so every value of that field on every contact or entity is destroyed with it.
- `UpdateFieldDefinition` assigns `Type` and `Constraints` in place
  (`backend/controllers/field_definition_controller.go`). A field can move from string to enum, or
  gain a narrower regex/range, while existing rows keep values that no longer validate. The
  controller test pins the in-place string→enum change.
- The lifecycle rules live in the controller, not in one operation/service. The web UI, REST,
  account bundle/CSV import-export and a future MCP write surface can each acquire their own
  variation of "delete", "retype" or "save values".
- Full-replace value writers (`PUT /contacts/:id/field-values`, the entity equivalent, bulk update,
  contact merge) delete values that are absent from the submitted set. Once a definition can be
  retired, those writers must not delete its values just because the field is no longer in the active
  set.
- `docs/data-model.md` was corrected by #3166: it now tells the user that deleting a custom field
  permanently deletes its values. That is accurate for today's code, but it is the behaviour this
  ADR replaces for the default action.

The invariant we need is the one the issue states: **a schema change must never silently rewrite,
invalidate or delete what somebody already recorded.** We do not need Monica's template/page/section
engine, and we do not need to copy its structure versions. Our `FieldDefinition` is already the one
generic mechanism; this ADR keeps it and makes its lifecycle explicit.

## Decision

### 1. Definitions retire; they do not delete by default

`FieldDefinition` gains a nullable `retired_at` timestamp. `NULL` means active. Retiring is an
explicit lifecycle action, not a GORM soft delete and not a `DELETE` of the row:

- A retired definition is hidden from normal lists, contact/entity detail, projections (vCard,
  JSContact, CardDAV), contact CSV and entity CSV, and search.
- Its `FieldValue` rows are kept exactly as they are. No cascade runs on retire.
- Restoring clears `retired_at`; the values reappear unchanged. Restore appends the definition to the
  end of the active display order rather than reserving its old position.
- A retired definition can still be fetched by id and listed with an explicit
  `?include_retired=true` (the Settings view). It cannot be updated while retired; restore it first.
- The unique index remains `(user_id, target, key)` and still covers retired rows. A retired
  definition therefore reserves its key: creating a new definition with the same target and key is a
  checked conflict that names the retired definition, with restore offered. This prevents two
  definitions with the same machine name and prevents silently reusing a key with a different type.
  Purging the retired definition frees the key.

Rejected: reuse `gorm.DeletedAt` for retirement. Retirement is a visible lifecycle state with a
restore path, and the unique key must keep reserving the name while the data exists. A nullable
`retired_at` says that directly; `deleted_at` would make the field look like a normal soft-deleted
row and invite `Unscoped()` reads that bypass the lifecycle.

### 2. Guarded edits: types are immutable once values exist; constraints must validate

`FieldDefinition` writes go through one lifecycle operation, never a direct `db.Save` of a loaded
definition. The rules are:

| Change | No values | Values exist |
|---|---|---|
| Label, group, position | allowed | allowed |
| Key, target | immutable | immutable |
| Type | allowed | **refused** |
| `constraints.multi` | allowed | **refused** |
| Enum values | allowed | add values allowed; remove/replace only when no existing value uses the removed value |
| `min` / `max` / `maxLength` | allowed | widening allowed; narrowing only if every existing value still validates |
| `pattern` | allowed | any change only if every existing value still validates |
| Projection | allowed | allowed; reproject and audit |
| Sensitivity | allowed | allowed; reindex and audit |

The implementation rule is simpler than the table: **after any change, every existing value must
validate against the new definition.** The service may short-circuit changes that are provably
additive (higher `maxLength`, lower `min`, higher `max`, added enum values), but the invariant is the
same. A change that would leave any value invalid is refused with a reason code, the number of
incompatible values and a bounded sample of affected entity ids — never the values themselves.

A breaking change has one path: create a new definition with a new key, migrate the values through an
explicit `PreviewMigration`/`MigrateValues` operation, then retire the old definition. The migration
operation:

- takes a caller-supplied mapping for the old→new representation;
- previews how many values would migrate, how many would be dropped and why, without writing;
- writes only after confirmation, in one transaction, and records an audit event;
- never runs implicitly on save, import or bundle restore.

The first implementation may ship refusal plus manual create-new-field before the migration UI; the
important part is that no in-place retype path exists. The migration operation is a follow-up
implementation slice, not a licence to keep the current in-place assignment.

### 3. Purge is explicit, two-step and audited

Retire is the default "delete this field" action. Permanent deletion is a separate action:

- `DELETE /field-definitions/:id` **retires** (semantic change from today; see Consequences).
- `POST /field-definitions/:id/restore` restores.
- `DELETE /field-definitions/:id/purge` permanently deletes a **retired** definition and its values.
  It is a checked conflict on an active definition: retire first.
- Purge requires an explicit confirmation value: `DELETE /field-definitions/:id/purge?confirm=<key>`,
  where `<key>` is the definition's machine key. A missing or mismatched confirmation is a 400, not a
  silent delete.
- Purge runs in one transaction: snapshot the definition metadata and value count for the audit
  event, then delete the definition; the existing `ON DELETE CASCADE` removes the values.
- The audit record names the definition, the actor, the value count and the surface. It never
  contains the values.
- There is no automatic retention purge of retired definitions in a self-hosted instance. The owner
  decides. The UI warns that purge cannot be undone and offers an account bundle export first.

### 4. The existing audit trail is the change history

Do not add a second `field_definition_changes` table. The audit log already provides an append-only,
tamper-evident record of create/update/delete with a redacted before-snapshot, retention, an export
path and a user-scoped read API. Add:

- `AuditEntityFieldDefinition = "field_definition"` to the entity-type vocabulary (the
  `entity_type` column has no CHECK constraint; the Go/OpenAPI vocabulary is the pin) and the
  `operation` CHECK constraint;
- the lifecycle operation tokens (`retire`; `restore` and `purge` already exist) where they are not
  already permitted;
- model/service audit hooks for create, update, retire, restore and purge.

A Settings "history" view, if wanted, reads the caller's own audit events filtered by
`entity_type=field_definition` and `entity_id`. It is a view over the same log, not a second history
store. The audit retention policy applies; nothing about a retired definition's values is copied
into the audit log.

### 5. One operation boundary for definitions and value replacement

Add `services.CustomFieldService` (the name can settle at implementation) owning:

- definition create, update, retire, restore, purge and reorder;
- the full-replace contact and entity field-value operations;
- the shared "which definitions are active" query used by projections, search and exports.

Controllers become thin adapters over this service. The web/REST, account bundle/CSV import-export,
bulk update, contact merge and any future MCP write surface call it. The service owns transactions,
ownership scoping, validation and audit recording. Controllers must not assign `Type` or
`Constraints` directly.

The value-replacement rule is part of the service contract: **a full replace may delete values only
for active definitions that are absent from the payload.** Values belonging to retired definitions
are preserved untouched. This applies to:

- `PUT /contacts/:id/field-values` and the entity equivalent;
- `BulkUpdateFields`;
- contact merge (retired values follow the same merge rules as active values; no value is dropped
  merely because the definition is retired);
- account bundle restore and CSV import;
- MCP contact create/update when it writes field values.

The existing controller comments about "full-overwrite by design" remain true for the active set;
they must not be read as permission to delete retired data.

### 6. Surfaces and representation

- **REST/OpenAPI:** `FieldDefinition` responses gain nullable `retired_at` (additive).
  `GET /field-definitions` excludes retired by default and accepts `?include_retired=true`.
  `GET /contacts/:id/field-values` and the entity equivalent return active values by default and
  accept `?include_retired=true` for the owner. The reorder payload must contain every **active**
  definition exactly once; retired rows are outside the reorder set.
- **Web:** Settings shows active fields and a separate retired section with Restore and Delete
  permanently. The delete dialog becomes "Retire field" and explains that values are kept; the purge
  dialog carries the irreversible warning. The contact/entity forms render active definitions only.
- **vCard / JSContact / CardDAV / contact shares:** retired definitions are not projected. Existing
  stored values remain and reappear on restore.
- **Contact/entity CSV export:** active definitions only. Retired values are not columns.
- **Account bundle:** includes retired definitions with `retired_at` and all their values, so a
  restore round-trips. Older bundles without `retired_at` import as active.
- **CSV import:** resolves columns against active definitions only. A column whose key belongs to a
  retired definition is reported as a diagnostic and skipped; the bundle is the lossless restore
  path. The import must not resurrect a retired definition or invent a second one with the same key.
- **Search:** retired definitions are not indexed. Retire removes the definition's search rows;
  restore reindexes. #3158 implements this against the same active-definition query.
- **MCP:** no field-definition write tools in 1.9.0. Contact create/update may write values for
  active definitions only; retired values are preserved by the shared value service, and the MCP
  sensitive-field preservation rule applies to them as well.

### 7. Target extension contract (#3151, folded in)

Keep the closed target enum (`contact`, `organisation`, `place`, `pet`) for now. There is no new
target in this ADR and no `TargetDescriptor` registry until a second new target is actually approved.

A future target must declare and implement, in one place:

- ownership scoping and the stable value key (`entity_id` today);
- validation, sensitivity filtering and projection (or an explicit internal-only decision);
- search indexing and reindex-on-change;
- account bundle, CSV import/export and restore coverage;
- REST/OpenAPI and MCP representation;
- web and Android rendering;
- retire/restore/purge and delete-cascade behaviour;
- merge/conflict behaviour where the target can be merged.

Two guardrails:

1. No parallel user-defined-field table. Extending a target means extending `FieldDefinition`, not
   inventing a second field system.
2. A target is not "added" until the closed enum, the `FieldDefinitionTargetIsEntity` helper, the
   OpenAPI enum, the UI target list and the bundle/CSV/search handling all agree. A test enumerates
   the enum and fails when a target has no declared handling. Life events are the first candidate
   (smallest useful extension), activities second; neither is committed here.

## Consequences

- **Existing data is safe going forward.** Retire and guard edits preserve values; purge is the only
  destructive path and is explicit. Values destroyed before this ADR are still unrecoverable; the
  docs already say so.
- **The default `DELETE` changes meaning.** It now retires instead of destroying. The route and
  response shape stay; a client that expected storage to be freed immediately must call purge. This
  is a deliberate safety change and must be called out in the API reference, help centre and
  changelog. It does not break the URL, the data model or a client's ability to read contacts.
- **Retired rows reserve keys and storage.** The owner must purge to reuse a key or reclaim space.
  That is the price of not silently losing data.
- **Every full-replace value writer must be revisited.** The controller-level `Replace...` paths,
  bulk update, merge, bundle restore and MCP must share the "active only for deletion" rule. A
  missing writer is a data-loss bug; tests must pin each one.
- **Bundle and CSV diverge on purpose.** The bundle is the full-fidelity backup; CSV is an active
  view. This must be documented so a user does not use CSV as a schema archive.
- **Audit retention applies to schema history.** The audit trail is the history; if the retention job
  purges old events, old schema changes are no longer visible. The current definition and its
  `retired_at` state remain.
- **Search and projection need the active filter.** #3158 and `projectCustomFields` must use the
  service's active-definition query. A missed filter leaks retired values back into search or vCard
  export.
- **Migration is additive.** `retired_at` defaults to `NULL`; existing definitions stay active and
  existing values are untouched. The audit CHECK gains the new entity type/operation. The schema
  parity test and the account bundle DTO must be updated together.

## Rejected options

- **Status quo.** Simplest, but destroys data on delete and silently invalidates values on retype. It
  contradicts the project's own no-silent-data-loss posture and the corrected `docs/data-model.md`.
- **Immutable definition versions.** Every change mints a new definition version and values point at
  a version. Strongest "nothing changes under your feet", but it adds a version column to every
  value, a version-aware projection/search/bundle path and a UI for pinned versions. The current
  need is met by retire + guarded edits + the audit trail; versioning can be added later without
  changing this decision's invariant.
- **Full structure engine (templates/pages/sections).** Conflicts with the neutral Card model and
  imports Monica's template taxonomy. It is not needed to solve this problem.
- **A second `field_definition_changes` table.** Duplicates the audit trail's append-only,
  tamper-evident, retained and user-scoped record. Use the audit trail.
- **Keeping `DELETE` as hard delete and adding retire as a separate action.** Existing clients would
  keep destroying data; the safety fix would not reach them. Retire must be the default.
- **Allowing any type change when every existing value happens to validate.** Type changes are
  semantic, not just validation changes (string `"true"` versus boolean `true`). Refuse once values
  exist; use the explicit migration path.

## Follow-ups

Implementation issues, in dependency order, after this ADR is accepted:

1. **Schema and model:** migration for `retired_at`; audit entity/operation CHECK update; schema
   parity; account bundle DTO with `retired_at`; model helpers for active/retired queries.
2. **Lifecycle service and REST:** `CustomFieldService`; create/update/retire/restore/purge/reorder;
   guarded edit validation; new reason codes; OpenAPI and authorization matrix; `include_retired`
   list and value reads.
3. **Value-writer preservation:** move contact/entity full-replace into the service; update bulk
   update, contact merge, bundle import and CSV import; tests proving retired values survive every
   writer.
4. **Web:** retired section in Settings; retire/restore/purge dialogs and copy; contact/entity forms
   active-only; history view over audit events if wanted.
5. **Projection/search/export:** active filter in `projectCustomFields`, vCard/JSContact/CardDAV,
   contact/entity CSV; #3158 reindex hooks; tests.
6. **Migration operation:** preview + apply for a new definition, with mapping and audit; the UI can
   follow.
7. **Docs/changelog:** data model, API reference, help centre, ADR index, changelog fragment.

Tests that must exist before the first slice merges:

- retire preserves values and removes the definition from normal lists, projections, CSV and search;
- restore brings the values back and reindexes/reprojects;
- `DELETE` retires; purge on an active definition is refused; purge on a retired one requires
  confirmation, removes the values and audits the count;
- string→enum (and any type change) with values is refused;
- narrowing a constraint with an incompatible value is refused; widening is allowed;
- contact/entity field-value PUT, bulk update, merge and bundle restore do not delete retired values;
- account bundle round-trips retired definitions and values; old bundles import as active;
- creating a definition with a retired key is a conflict that names the retired definition;
- cross-account access is 404, never 403;
- real migrated schema via `dbtest`, not `AutoMigrate`.
