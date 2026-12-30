import { expect, test } from 'vitest';
import { importWarningKey } from './importWarning';

test('known concepts map to their key, anything else to undefined', () => {
  expect(importWarningKey('birthday')).toBe('contacts.import.warning.birthday');
  expect(importWarningKey('anniversary')).toBe('contacts.import.warning.anniversary');
  // Issue #4427: the merge kept the existing contact's conflicting value.
  expect(importWarningKey('not_carried')).toBe('contacts.import.warning.not_carried');
  expect(importWarningKey('nickname')).toBeUndefined();
  expect(importWarningKey('')).toBeUndefined();
  expect(importWarningKey(undefined)).toBeUndefined();
});
