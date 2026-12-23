import { expect, test } from 'vitest';
import {
  LINK_FIELD_TYPE_ICON_FALLBACK,
  LINK_FIELD_TYPE_ICON_OPTIONS,
  LINK_FIELD_TYPE_ICONS,
  resolveLinkFieldTypeIcon,
} from './linkFieldTypeIcons';
import {
  LINK_FIELD_TYPE_ICON_FALLBACK_NAME,
  LINK_FIELD_TYPE_ICON_NAMES,
  LINK_FIELD_TYPE_ICON_PATHS,
} from './linkFieldTypeIcons.generated';

test('exposes the shared generated icon map, options and fallback', () => {
  expect(LINK_FIELD_TYPE_ICONS).toEqual(LINK_FIELD_TYPE_ICON_PATHS);
  expect(LINK_FIELD_TYPE_ICON_OPTIONS).toEqual(LINK_FIELD_TYPE_ICON_NAMES);
  expect(LINK_FIELD_TYPE_ICON_FALLBACK_NAME).toBe('mdiLink');
  expect(LINK_FIELD_TYPE_ICON_FALLBACK).toBe(
    LINK_FIELD_TYPE_ICON_PATHS[LINK_FIELD_TYPE_ICON_FALLBACK_NAME],
  );
  expect(LINK_FIELD_TYPE_ICONS.mdiMastodon).toBe(LINK_FIELD_TYPE_ICON_PATHS.mdiMastodon);
  expect(LINK_FIELD_TYPE_ICON_OPTIONS).toContain('mdiMastodon');
  expect(LINK_FIELD_TYPE_ICON_OPTIONS).not.toContain('mdiTumblr');
});

test('resolves every shared-set icon to its generated path', () => {
  for (const name of LINK_FIELD_TYPE_ICON_NAMES) {
    expect(resolveLinkFieldTypeIcon(name)).toBe(LINK_FIELD_TYPE_ICON_PATHS[name]);
  }
  expect(resolveLinkFieldTypeIcon('mdiMastodon')).toBe(LINK_FIELD_TYPE_ICON_PATHS.mdiMastodon);
  expect(resolveLinkFieldTypeIcon('mdiMastodon')).not.toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
});

test.each(['mdiTumblr', 'junk', '', undefined, 'toString', '__proto__', 'constructor'])(
  'falls back to the mdiLink path for unknown icon %j',
  (icon) => {
    expect(resolveLinkFieldTypeIcon(icon)).toBe(LINK_FIELD_TYPE_ICON_PATHS.mdiLink);
    expect(resolveLinkFieldTypeIcon(icon)).toBe(LINK_FIELD_TYPE_ICON_FALLBACK);
  },
);
