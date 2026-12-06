// Test-only token modules: stand-ins for generated/tokens.ts so tests can run
// the registry, provider and pages against themes other than the shipped one.
// `vi.mock('./generated/tokens', async () => (await import('./testTokens')).multiThemeModule())`.
import type { ThemeRoles, ThemeTokens } from './generated/tokens';

/** A distinct, fully saturated colour for each index (golden-angle hue steps). */
export function hot(index: number): string {
  const h = (index * 137.508) % 360;
  const f = (n: number) => {
    const k = (n + h / 30) % 12;
    const v = 0.5 - 0.5 * Math.max(-1, Math.min(k - 3, 9 - k, 1));
    return Math.round(v * 255)
      .toString(16)
      .padStart(2, '0');
  };
  return `#${f(0)}${f(8)}${f(4)}`.toUpperCase();
}

/** Every role a different hot colour; `seed` shifts the whole set. */
export function scrambledRoles(seed = 0): ThemeRoles {
  let i = seed * 100;
  const next = () => hot(i++);
  const fill = () => ({ main: next(), contrastText: next(), dark: next() });
  return {
    primary: fill(),
    secondary: fill(),
    success: fill(),
    warning: fill(),
    error: fill(),
    info: fill(),
    background: { default: next(), paper: next() },
    surface: { default: next(), raised: next(), sunken: next() },
    text: { primary: next(), secondary: next(), onBrand: next(), onBrandMuted: next() },
    border: { strong: next(), subtle: next() },
    divider: next(),
    action: { selected: next(), hover: next() },
    focus: { ring: next() },
    avatar: Array.from({ length: 8 }, () => fill()),
  };
}

function theme(
  id: string,
  group: ThemeTokens['group'],
  sortOrder: number,
  tier: ThemeTokens['tier'],
  seed: number,
): ThemeTokens {
  return {
    id,
    label: id,
    description: `${id} description.`,
    group,
    sortOrder,
    tier,
    borderWidth: tier === 'high-contrast' ? 2 : 1,
    focusRingWidth: tier === 'high-contrast' ? 3 : 2,
    light: scrambledRoles(seed),
    dark: scrambledRoles(seed + 1),
  };
}

/** Only the default theme, every role scrambled. */
export function scrambledModule() {
  return {
    DEFAULT_THEME_ID: 'mycorrhizal',
    THEME_TOKENS: { mycorrhizal: theme('mycorrhizal', 'everyday', 10, 'standard', 1) },
  };
}

/** Default + seasonal + high-contrast + low-contrast, deliberately listed out of order. */
export function multiThemeModule() {
  return {
    DEFAULT_THEME_ID: 'mycorrhizal',
    THEME_TOKENS: {
      'bold-contrast': theme('bold-contrast', 'accessibility', 10, 'high-contrast', 4),
      sprout: theme('sprout', 'seasonal', 20, 'standard', 3),
      mycorrhizal: theme('mycorrhizal', 'everyday', 10, 'standard', 1),
      'dim-light': theme('dim-light', 'accessibility', 20, 'low-contrast', 5),
    },
  };
}
