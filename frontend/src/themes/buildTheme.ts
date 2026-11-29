// buildTheme: the single place MUI's createTheme overrides live. It reads only
// generated theme tokens (src/themes/generated/tokens.ts, from assets/themes/*.json)
// plus the theme's optional borderWidth / focusRingWidth -- no colour literals.
// Standard: docs/design/theme-standards.md.
import { alpha, createTheme, type Theme } from '@mui/material/styles';
import type { ThemeRoles } from './generated/tokens';

export type ThemeMode = 'light' | 'dark';

export interface BuildThemeOptions {
  /** Theme's optional borderWidth (px); defaults to 1. */
  borderWidth?: number;
  /** Theme's optional focusRingWidth (px); defaults to 2. */
  focusRingWidth?: number;
  /**
   * The fixed brand anchor for the top bar. The app bar does not flip between
   * modes (a bright full-bleed bar would fight the dark chrome), so the
   * provider passes the light-mode primary here for both modes.
   */
  brandBar?: { main: string; contrastText: string };
}

declare module '@mui/material/styles' {
  interface Palette {
    /** Fixed brand anchor behind the AppBar and its foreground. */
    brandBar: { main: string; contrastText: string };
  }
  interface PaletteOptions {
    brandBar?: { main: string; contrastText: string };
  }
}

const REDUCED_MOTION = `
  @media (prefers-reduced-motion: reduce) {
    *, *::before, *::after {
      animation-duration: 0.01ms !important;
      animation-iteration-count: 1 !important;
      transition-duration: 0.01ms !important;
      scroll-behavior: auto !important;
    }
  }
`;

export function buildTheme(
  roles: ThemeRoles,
  mode: ThemeMode,
  options: BuildThemeOptions = {},
): Theme {
  const borderWidth = options.borderWidth ?? 1;
  const focusRingWidth = options.focusRingWidth ?? 2;
  const dark = mode === 'dark';
  const brandBar = options.brandBar ?? {
    main: roles.primary.main,
    contrastText: roles.primary.contrastText,
  };
  const status = (r: ThemeRoles['primary']) => ({
    main: r.main,
    dark: r.dark,
    contrastText: r.contrastText,
  });

  return createTheme({
    palette: {
      mode,
      primary: status(roles.primary),
      secondary: status(roles.secondary),
      success: status(roles.success),
      warning: status(roles.warning),
      error: status(roles.error),
      info: status(roles.info),
      background: { default: roles.background.default, paper: roles.background.paper },
      text: { primary: roles.text.primary, secondary: roles.text.secondary },
      divider: roles.divider,
      brandBar,
    },

    shape: { borderRadius: 10 },

    typography: {
      fontFamily: `"IBM Plex Sans", "Fira Sans", -apple-system, BlinkMacSystemFont, "Segoe UI", "Roboto", "Oxygen", "Ubuntu", "Cantarell", "Helvetica Neue", "Droid Sans", sans-serif`,
      ...(dark ? {} : { subtitle1: { fontWeight: 500 } }),
      body2: { color: roles.text.secondary },
      // T63: h5 is used exclusively for page-level headings app-wide; overline
      // for section-subheading labels. Safe to theme globally (h6/subtitle*/body2
      // are reused too widely, including inside dialogs).
      h5: { fontFamily: '"EB Garamond", serif' },
      overline: { fontFamily: '"IBM Plex Mono", monospace' },
    },

    components: {
      // #186: MUI's default `.Mui-focusVisible` tint is ~1.3:1 on every surface
      // here, far under the 3:1 floor of 1.4.11. A real outline on MuiButtonBase
      // covers Button/IconButton/ListItemButton/Tab/MenuItem/Chip in one place.
      MuiButtonBase: {
        styleOverrides: {
          root: {
            '&.Mui-focusVisible': {
              outline: `${focusRingWidth}px solid ${roles.focus.ring}`,
              outlineOffset: '2px',
            },
          },
        },
      },

      MuiCard: {
        styleOverrides: {
          root: dark
            ? { backgroundImage: 'none', border: `${borderWidth}px solid ${roles.divider}` }
            : {
                boxShadow: `0px 1px 2px ${alpha(roles.text.primary, 0.06)}, 0px 2px 8px ${alpha(roles.text.primary, 0.04)}`,
              },
        },
      },

      // #2874: MUI gives `.MuiAlert-message` `overflow: auto`; a long unbreakable
      // run would make it an unfocusable scroll container (axe
      // `scrollable-region-focusable`). Break long words instead.
      MuiAlert: { styleOverrides: { message: { overflowWrap: 'anywhere' } } },

      MuiAppBar: {
        styleOverrides: {
          root: {
            boxShadow: 'none',
            ...(dark ? { backgroundColor: brandBar.main, color: brandBar.contrastText } : {}),
          },
        },
      },

      ...(dark
        ? {
            MuiPaper: { styleOverrides: { root: { backgroundImage: 'none' } } },
            // T62: scoped to color="default" so semantic chips keep their palette colours.
            MuiChip: {
              variants: [
                {
                  props: { color: 'default' as const },
                  style: { backgroundColor: roles.divider, color: roles.text.primary },
                },
              ],
            },
          }
        : { MuiChip: { styleOverrides: { root: { fontWeight: 500 } } } }),

      // surface.raised: one step above background.paper -- dialogs/menus/popovers.
      MuiDialog: { styleOverrides: { paper: { backgroundColor: roles.surface.raised } } },
      MuiPopover: { styleOverrides: { paper: { backgroundColor: roles.surface.raised } } },
      MuiMenu: { styleOverrides: { paper: { backgroundColor: roles.surface.raised } } },

      // #194: honour prefers-reduced-motion (WCAG 2.3.3) globally.
      MuiCssBaseline: { styleOverrides: REDUCED_MOTION },
    },
  });
}
