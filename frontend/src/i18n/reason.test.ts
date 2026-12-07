import { describe, expect, test } from 'vitest';
import i18n from './config';
import { localizeReason } from './reason';

describe('localizeReason', () => {
  test('renders a count-bearing reason family in the matching plural form', async () => {
    await i18n.changeLanguage('en');

    expect(localizeReason('contact_field_definition_constraints_incompatible', { count: 1 })).toBe(
      '1 existing value would no longer be valid under the new constraints',
    );
    expect(localizeReason('contact_field_definition_constraints_incompatible', { count: 3 })).toBe(
      '3 existing values would no longer be valid under the new constraints',
    );
  });

  test('returns undefined when a plural reason is missing its count', async () => {
    await i18n.changeLanguage('en');

    expect(localizeReason('contact_field_definition_constraints_incompatible', {})).toBeUndefined();
  });

  test('returns undefined for an unknown reason code', () => {
    expect(localizeReason('not_a_real_reason', {})).toBeUndefined();
  });
});
