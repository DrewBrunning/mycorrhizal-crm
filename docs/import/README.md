---
title: Source imports
parent: Reference
has_children: true
nav_order: 10
description: How each import source maps onto Mycorrhizal.
---

# Source imports — mapping reference

This directory documents the source-import mappings (ADR 0007, issues #351 and #353): what each
source system's data becomes here, and what it cannot carry. Read the table for the source you are
about to import *before* trusting the import.

## Shared behavior

Both mappers (Meerkat, Monica) feed one shared engine (`backend/services/import_source.go`) that:

- persists contacts through `ApplyRecordToContact` onto the neutral `Card`/`CRMEnvelope` model
  (RFC 9553/9554/9555), exactly like the REST API;
- writes the whole import in one transaction, so a failed record leaves nothing behind;
- reports every loss/degradation per record with its **record**, **field**, and **category**
  (`unsupported` = no home anywhere; `lossy` = degraded; `transformed` = mapped with a change;
  `invalid` = rejected; `skipped` = deliberate policy skip, e.g. a soft-deleted source row);
- records every produced row in `import_source_links` keyed by `(system, external_id, user_id)`,
  so **re-running the same import never duplicates**;
- scopes every read and write to the importing user.

## Sources

| Source | Path | Fixture | Mapping table | Known limitations |
|---|---|---|---|---|
| [Meerkat](meerkat-mapping.html) | direct read of the Meerkat SQLite database | `testdata/meerkat-fixture/` | [table](meerkat-mapping.html#mapping) | photos, dangling relationships, multi-user ambiguity |
| [Meerkat live API](meerkat-mapping.html#live-api-import-issue-2013) | a running Meerkat (token or login) via `meerkatapi` | `internal/meerkatapifake` | [table](meerkat-mapping.html#mapping) | photos transfer; `v1.0-v1.4` and `v1.5-v1.7` adapters, feature-detected |
| [Monica](monica-mapping.html) | a fetched `monica.Snapshot` (live client in #549) | `testdata/monica-fixture/` | [table](monica-mapping.html#mapping) | avatars deferred, tasks/debts → notes, reciprocal collapse |
| [Monica v6 (prototype)](monica-v6-mapping.html) | the v6 account export (`POST /api/v1/exports`) | `testdata/monica-v6-fixture/` | [table](monica-v6-mapping.html#mapping) | sensitive scope required, profiles and custom template fields named as losses |

## Entities in backups

Reusable organisations, places and pets travel only in the account bundle and the flat CSV backup, and are
never created by a source import. See [Entities in the account bundle and CSV backup](entity-backup.html).
