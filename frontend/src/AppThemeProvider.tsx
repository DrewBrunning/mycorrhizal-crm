import CssBaseline from '@mui/material/CssBaseline';
import { createTheme, ThemeProvider } from '@mui/material/styles';
import {
  createContext,
  type ReactNode,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { muiLocaleFor } from './i18n/muiLocale';
import { buildThemeFor, DEFAULT_THEME_ID, highContrastThemeId, isThemeId } from './themes';

export type ThemePreference = 'system' | 'light' | 'dark';

interface ThemePreferenceContextValue {
  preference: ThemePreference;
  setPreference: (preference: ThemePreference) => void;
  mode: 'light' | 'dark';
  /** Which theme (assets/themes/<id>.json) is active; orthogonal to `mode`. */
  themeId: string;
  setThemeId: (themeId: string) => void;
}

const ThemePreferenceContext = createContext<ThemePreferenceContextValue | undefined>(undefined);

const THEME_PREFERENCE_STORAGE_KEY = 'themePreference';
const THEME_ID_STORAGE_KEY = 'themeId';

// A stored id that no longer exists falls back to the default theme. With
// nothing stored, a user who asks the OS for more contrast gets the
// high-contrast-tier theme when one ships (a no-op until it does).
const getStoredThemeId = (): string => {
  if (typeof window === 'undefined') {
    return DEFAULT_THEME_ID;
  }

  const stored = window.localStorage.getItem(THEME_ID_STORAGE_KEY);
  if (stored !== null) {
    return isThemeId(stored) ? stored : DEFAULT_THEME_ID;
  }

  const highContrast = highContrastThemeId();
  if (
    highContrast &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-contrast: more)').matches
  ) {
    return highContrast;
  }

  return DEFAULT_THEME_ID;
};

const getStoredPreference = (): ThemePreference => {
  if (typeof window === 'undefined') {
    return 'system';
  }

  const storedValue = window.localStorage.getItem(THEME_PREFERENCE_STORAGE_KEY);
  if (storedValue === 'light' || storedValue === 'dark' || storedValue === 'system') {
    return storedValue;
  }

  return 'system';
};

const getSystemPrefersDark = () => {
  if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
    return false;
  }

  return window.matchMedia('(prefers-color-scheme: dark)').matches;
};

/**
 * A theme and mode pinned for this page load only (the theme gallery's
 * `?theme=&mode=` override): nothing is read from or written to localStorage.
 */
export interface ForcedTheme {
  themeId: string;
  mode: 'light' | 'dark';
}

export function AppThemeProvider({
  children,
  forced,
}: {
  children: ReactNode;
  forced?: ForcedTheme;
}) {
  const { i18n } = useTranslation();
  const [preference, setPreference] = useState<ThemePreference>(() =>
    forced ? forced.mode : getStoredPreference(),
  );
  const [themeId, setThemeIdState] = useState<string>(() =>
    forced ? forced.themeId : getStoredThemeId(),
  );
  const [systemPrefersDark, setSystemPrefersDark] = useState(() => getSystemPrefersDark());

  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') {
      return;
    }

    const mediaQuery = window.matchMedia('(prefers-color-scheme: dark)');
    const handleChange = (event: MediaQueryListEvent) => setSystemPrefersDark(event.matches);

    if (typeof mediaQuery.addEventListener === 'function') {
      mediaQuery.addEventListener('change', handleChange);
    } else {
      mediaQuery.addListener(handleChange);
    }

    return () => {
      if (typeof mediaQuery.removeEventListener === 'function') {
        mediaQuery.removeEventListener('change', handleChange);
      } else {
        mediaQuery.removeListener(handleChange);
      }
    };
  }, []);

  useEffect(() => {
    if (typeof window === 'undefined') {
      return;
    }

    if (forced) {
      return;
    }

    window.localStorage.setItem(THEME_PREFERENCE_STORAGE_KEY, preference);
  }, [preference, forced]);

  // Only an explicit choice is persisted, so the prefers-contrast default above
  // keeps applying until the user picks a theme.
  const setThemeId = useCallback(
    (next: string) => {
      const id = isThemeId(next) ? next : DEFAULT_THEME_ID;
      setThemeIdState(id);
      if (forced) {
        return;
      }
      try {
        window.localStorage.setItem(THEME_ID_STORAGE_KEY, id);
      } catch {
        // Storage can be blocked (private mode); the choice still applies for this session.
      }
    },
    [forced],
  );

  const mode: 'light' | 'dark' =
    preference === 'system' ? (systemPrefersDark ? 'dark' : 'light') : preference;
  // `i18n.language` may carry a region (`de-DE`); muiLocaleFor reduces it to
  // the base language and falls back to English for anything unsupported.
  const language = i18n.language;
  // createTheme(base, locale) merges MUI's locale fragment into the base
  // theme. Recomputing when the language changes is what re-renders MUI's
  // built-in labels (issue #1787) instead of leaving them English.
  const theme = useMemo(
    () => createTheme(buildThemeFor(themeId, mode), muiLocaleFor(language)),
    [themeId, mode, language],
  );

  // Mirrors `mode` onto the document root so colors.css's plain-CSS custom
  // properties (used outside MUI's own styling) can respond to the same
  // effective mode -- including a manual override, not just system
  // preference, which a `prefers-color-scheme` media query alone would miss.
  useEffect(() => {
    if (typeof document === 'undefined') {
      return;
    }

    document.documentElement.setAttribute('data-color-mode', mode);
    document.documentElement.setAttribute('data-theme', themeId);
  }, [mode, themeId]);
  const contextValue = useMemo(
    () => ({
      preference,
      setPreference,
      mode,
      themeId,
      setThemeId,
    }),
    [preference, mode, themeId, setThemeId],
  );

  return (
    <ThemePreferenceContext.Provider value={contextValue}>
      <ThemeProvider theme={theme}>
        <CssBaseline enableColorScheme />
        {children}
      </ThemeProvider>
    </ThemePreferenceContext.Provider>
  );
}

export const useThemePreference = () => {
  const context = useContext(ThemePreferenceContext);

  if (!context) {
    throw new Error('useThemePreference must be used within AppThemeProvider');
  }

  return context;
};
