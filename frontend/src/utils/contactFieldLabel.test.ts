import contactMergeGo from '@backend/services/contact_merge_service.go?raw';
import importServiceGo from '@backend/services/import_service.go?raw';
import { afterEach, describe, expect, test } from 'vitest';
import { IMPORTABLE_CONTACT_FIELDS } from '../api/import';
import i18n from '../i18n/config';
import { contactFieldLabel } from './contactFieldLabel';

const UNMAPPED = 'server label';

afterEach(async () => {
  await i18n.changeLanguage('en');
});

// Rows of a Go scalar table: {"job_title", "Job Title", func(...
function goScalarKeys(source: string, tableStart: string): string[] {
  const start = source.indexOf(tableStart);
  expect(start, `${tableStart} not found`).toBeGreaterThan(-1);
  const table = source.slice(start, source.indexOf('\n}\n', start));
  return [...table.matchAll(/^\t\{"(\w+)", "/gm)].map((m) => m[1]);
}

describe('contactFieldLabel', () => {
  test('uses sentence case in English, whatever the server sent', () => {
    expect(contactFieldLabel(i18n.t, 'job_title', 'Job Title')).toBe('Job title');
    expect(contactFieldLabel(i18n.t, 'how_we_met', 'How We Met')).toBe('How we met');
  });

  test('follows the UI language', async () => {
    await i18n.changeLanguage('de');
    expect(contactFieldLabel(i18n.t, 'firstname', 'First Name')).toBe('Vorname');
    expect(contactFieldLabel(i18n.t, 'email_label')).toBe('E-Mail – Typ');
  });

  test('falls back to the server label, then the key, for an unknown field', () => {
    expect(contactFieldLabel(i18n.t, 'shoe_size', 'Shoe Size')).toBe('Shoe Size');
    expect(contactFieldLabel(i18n.t, 'shoe_size')).toBe('shoe_size');
    expect(contactFieldLabel(i18n.t, 'constructor', 'Constructor')).toBe('Constructor');
  });

  // The server's tables are the source of truth: a field added there without a
  // translation here would show its English label in every language.
  test('covers every field the server can report', () => {
    const merge = goScalarKeys(contactMergeGo, 'var mergeScalarFields = ');
    const importDiff = goScalarKeys(importServiceGo, 'var importMergeDiffScalars = ');
    const policies = [...contactMergeGo.matchAll(/^const \w+PolicyConflictField = "(\w+)"/gm)].map(
      (m) => m[1],
    );
    expect(merge).toHaveLength(17);
    expect(importDiff).toHaveLength(16);
    expect(policies).toEqual(['cadence_policy', 'data_decay_policy']);

    const fields = new Set([...merge, ...importDiff, ...policies, ...IMPORTABLE_CONTACT_FIELDS]);
    const missing = [...fields].filter((f) => contactFieldLabel(i18n.t, f, UNMAPPED) === UNMAPPED);
    expect(missing).toEqual([]);
  });
});
