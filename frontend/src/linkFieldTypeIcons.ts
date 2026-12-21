// Shared link-field-type icon set (#3879/#3885) — the single closed set the
// web app renders and the settings picker offers. Generated from
// assets/link-field-type-icons.json; mirrors Android's MdiLinkIconPaths.
import {
  LINK_FIELD_TYPE_ICON_FALLBACK_NAME,
  LINK_FIELD_TYPE_ICON_NAMES,
  LINK_FIELD_TYPE_ICON_PATHS,
} from './linkFieldTypeIcons.generated';

export const LINK_FIELD_TYPE_ICONS: Record<string, string> = LINK_FIELD_TYPE_ICON_PATHS;

export const LINK_FIELD_TYPE_ICON_FALLBACK =
  LINK_FIELD_TYPE_ICON_PATHS[LINK_FIELD_TYPE_ICON_FALLBACK_NAME];

export const LINK_FIELD_TYPE_ICON_OPTIONS: readonly string[] = LINK_FIELD_TYPE_ICON_NAMES;

export function resolveLinkFieldTypeIcon(icon: string | undefined): string {
  if (icon && Object.hasOwn(LINK_FIELD_TYPE_ICONS, icon)) {
    return LINK_FIELD_TYPE_ICONS[icon];
  }
  return LINK_FIELD_TYPE_ICON_FALLBACK;
}
