import type { ForcedTheme } from '../AppThemeProvider';
import { resolveThemeId } from '../themes';

/**
 * `?theme=<id>&mode=light|dark` for this page load only. An unknown or missing
 * theme falls back to the default; a missing or unknown mode is light.
 */
export function forcedThemeFromSearch(search: string): ForcedTheme {
  const params = new URLSearchParams(search);
  return {
    themeId: resolveThemeId(params.get('theme')),
    mode: params.get('mode') === 'dark' ? 'dark' : 'light',
  };
}
