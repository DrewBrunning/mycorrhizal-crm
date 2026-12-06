// buildTheme: the single place MUI's createTheme overrides live. It reads only
// generated theme tokens (src/themes/generated/tokens.ts, from assets/themes/*.json)
// plus the theme's optional borderWidth / focusRingWidth -- no colour literals.
// Standard: docs/design/theme-standards.md.
import { createTheme, type Theme } from '@mui/material/styles';
import { APP_BAR_SCROLL_PADDING_CSS } from '../appBarHeight';
import type { ThemeRoles } from './generated/tokens';

export type ThemeMode = 'light' | 'dark';

/**
 * The one radius scale (#3047): `shape.borderRadius` for controls, 2x for
 * cards/dialogs. Components never carry their own radius numbers -- `sx`
 * `borderRadius: 1` and `2` are these two steps (they multiply the shape).
 */
const CONTROL_RADIUS = 10;
const CONTAINER_RADIUS = CONTROL_RADIUS * 2;

// MUI's stock elevation shadows, read once so floating-layer overrides stay
// static style objects (themeAccessibility.test.ts reads them without a theme).
const { shadows: STOCK_SHADOWS } = createTheme();

// #3100: the selected-row bar and the padding that gives its width back.
const BAR_WIDTH = 3;
const GUTTER_MINUS_BAR = 16 - BAR_WIDTH;
const TOGGLE_PADDING_Y = { small: 7, medium: 11, large: 15 };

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
  brandBar?: { main: string; contrastText: string; contrastTextMuted?: string };
}

declare module '@mui/material/styles' {
  interface Palette {
    /** Fixed brand anchor behind the AppBar and its foreground. */
    brandBar: { main: string; contrastText: string; contrastTextMuted: string };
    /** Theme roles beyond MUI's palette: the Surface primitive reads these (#3047). */
    surface: { default: string; raised: string; sunken: string };
    border: { subtle: string; strong: string };
    /** Opaque selected/hover row colours (#3100); not palette.action, which MUI spreads into Chips. */
    selection: { selected: string; hover: string };
    /** Photo-less contact fills, indexed deterministically by contact uid. */
    avatar: { main: string; contrastText: string }[];
  }
  interface PaletteOptions {
    brandBar?: { main: string; contrastText: string; contrastTextMuted?: string };
    surface?: { default: string; raised: string; sunken: string };
    border?: { subtle: string; strong: string };
    selection?: { selected: string; hover: string };
    avatar?: { main: string; contrastText: string }[];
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
  const brandBar = {
    main: options.brandBar?.main ?? roles.primary.main,
    contrastText: options.brandBar?.contrastText ?? roles.primary.contrastText,
    contrastTextMuted: options.brandBar?.contrastTextMuted ?? roles.text.onBrandMuted,
  };
  const status = (r: ThemeRoles['primary']) => ({
    main: r.main,
    dark: r.dark,
    contrastText: r.contrastText,
  });

  const rowBar = () => ({ borderInlineStart: `${BAR_WIDTH}px solid transparent` });
  const hoverRow = { backgroundColor: roles.action.hover };
  const selectedRow = {
    backgroundColor: roles.action.selected,
    borderInlineStartColor: roles.primary.main,
  };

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
      // #3100: opaque per-theme colours behind selected and hovered rows. Deliberately
      // not palette.action: MUI reads action.selected/hover for every default filled
      // Chip and more, so only the component overrides below consume these.
      selection: { selected: roles.action.selected, hover: roles.action.hover },
      brandBar,
      surface: roles.surface,
      border: roles.border,
      avatar: roles.avatar,
    },

    shape: { borderRadius: CONTROL_RADIUS },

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

      // #3100: selection is never colour alone (WCAG 1.4.1). A selected row paints the
      // theme's opaque action.selected and a 3px inline-start bar in primary.main. The
      // bar is a border (forced-colours mode drops box-shadows); every row reserves it
      // transparent and the start padding gives the 3px back, so content never shifts.
      MuiMenuItem: {
        styleOverrides: {
          root: ({ ownerState }) => ({
            ...rowBar(),
            ...(ownerState.disableGutters ? {} : { paddingInlineStart: GUTTER_MINUS_BAR }),
            '&:hover': hoverRow,
            '&.Mui-selected, &.Mui-selected:hover, &.Mui-selected.Mui-focusVisible': selectedRow,
          }),
        },
      },
      MuiListItemButton: {
        styleOverrides: {
          root: ({ ownerState }) => ({
            ...rowBar(),
            ...(ownerState.disableGutters ? {} : { paddingInlineStart: GUTTER_MINUS_BAR }),
            '&:hover': hoverRow,
            '&.Mui-selected, &.Mui-selected:hover, &.Mui-selected.Mui-focusVisible': selectedRow,
          }),
        },
      },
      // A tr's border sits on the row itself (MUI tables collapse borders).
      MuiTableRow: {
        styleOverrides: {
          root: {
            ...rowBar(),
            '&.MuiTableRow-hover:hover': hoverRow,
            '&.Mui-selected, &.Mui-selected:hover': selectedRow,
          },
        },
      },
      MuiToggleButton: {
        styleOverrides: {
          root: ({ ownerState }) => ({
            '&:hover': hoverRow,
            '&.Mui-selected, &.Mui-selected:hover': {
              backgroundColor: roles.action.selected,
              // 2px inset bottom border; the padding gives the extra pixel back.
              borderBottomWidth: 2,
              borderBottomColor: roles.primary.main,
              paddingBottom: TOGGLE_PADDING_Y[ownerState.size ?? 'medium'] - 1,
            },
          }),
        },
      },

      // #3047: every Paper-based surface (Card, Accordion, in-page Paper) is an
      // outlined surface -- a 1px `border.subtle` edge and no shadow. Floating
      // layers (menus, popovers, dialogs, toasts) put their shadow back below.
      MuiPaper: {
        defaultProps: { variant: 'outlined' },
        styleOverrides: {
          root: { backgroundImage: 'none' },
          outlined: { borderColor: roles.border.subtle, borderWidth: borderWidth },
        },
      },

      MuiCard: {
        defaultProps: { variant: 'outlined' },
        styleOverrides: {
          root: {
            // Match <Surface variant="panel">: a Card is the same bounded
            // surface, not a darker MUI Paper tint (#3047 follow-up).
            backgroundColor: roles.surface.raised,
            borderRadius: CONTAINER_RADIUS,
          },
        },
      },

      // #3047 follow-up: buttons are controls, not floating layers. MUI's
      // contained variant ships with a shadow; removing it leaves shadows to
      // dialogs, menus, popovers and toasts only.
      MuiButton: {
        styleOverrides: {
          root: { boxShadow: 'none', '&:hover': { boxShadow: 'none' } },
        },
      },

      // The tier's borderWidth is the visible outline of text fields and selects
      // too; the high-contrast theme's 2px requirement is not just for Paper.
      MuiOutlinedInput: {
        styleOverrides: {
          root: {
            borderRadius: CONTROL_RADIUS,
            // #3096: the resting outline is the theme's form-control border,
            // not MUI's rgba(0,0,0,0.23). Hover/focus/error/disabled keep MUI's.
            '& .MuiOutlinedInput-notchedOutline': { borderWidth, borderColor: roles.border.strong },
          },
        },
      },

      // #3102: MUI's default placeholder is currentColor at 0.42/0.5 opacity
      // (~2.4:1). Render it as secondary text at full opacity. MUI's
      // label[data-shrink=false] rule still hides it behind a floating label.
      MuiInputBase: {
        styleOverrides: {
          input: { '&::placeholder': { color: roles.text.secondary, opacity: 1 } },
        },
      },

      // #3096: track/thumb/rail use theme roles, not MUI's alpha defaults.
      // Disabled states keep MUI's defaults (exempt from 1.4.11).
      MuiSwitch: {
        styleOverrides: {
          root: {
            '& .MuiSwitch-switchBase:not(.Mui-disabled) + .MuiSwitch-track': {
              opacity: 1,
              backgroundColor: roles.border.strong,
            },
            '& .MuiSwitch-switchBase:not(.Mui-disabled) .MuiSwitch-thumb': {
              backgroundColor: roles.surface.raised,
            },
            '& .MuiSwitch-switchBase.Mui-checked:not(.Mui-disabled) + .MuiSwitch-track': {
              opacity: 1,
              backgroundColor: roles.primary.main,
            },
            '& .MuiSwitch-switchBase.Mui-checked:not(.Mui-disabled) .MuiSwitch-thumb': {
              backgroundColor: roles.primary.contrastText,
            },
          },
        },
      },
      MuiSlider: {
        styleOverrides: {
          root: {
            '&:not(.Mui-disabled) .MuiSlider-rail': {
              opacity: 1,
              backgroundColor: roles.border.strong,
            },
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
            border: 'none',
            ...(dark ? { backgroundColor: brandBar.main, color: brandBar.contrastText } : {}),
          },
        },
      },

      ...(dark
        ? {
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

      // surface.raised: one step above background.paper -- floating layers, which
      // are the only Paper-based things that keep a shadow (#3047).
      MuiDialog: {
        styleOverrides: {
          paper: {
            backgroundColor: roles.surface.raised,
            borderRadius: CONTAINER_RADIUS,
            boxShadow: STOCK_SHADOWS[24],
          },
        },
      },
      MuiPopover: {
        styleOverrides: {
          paper: { backgroundColor: roles.surface.raised, boxShadow: STOCK_SHADOWS[8] },
        },
      },
      MuiMenu: {
        styleOverrides: {
          paper: { backgroundColor: roles.surface.raised, boxShadow: STOCK_SHADOWS[8] },
        },
      },
      MuiAutocomplete: {
        styleOverrides: {
          paper: { backgroundColor: roles.surface.raised, boxShadow: STOCK_SHADOWS[8] },
          option: {
            ...rowBar(),
            paddingInlineStart: GUTTER_MINUS_BAR,
          },
          // MUI's own selected-option tint is declared on the listbox with the same
          // specificity as an option override and wins by order, so the selection
          // states live here, doubled (&&) to outrank it.
          listbox: {
            '&& .MuiAutocomplete-option.Mui-focused': hoverRow,
            '&& .MuiAutocomplete-option[aria-selected="true"], && .MuiAutocomplete-option[aria-selected="true"].Mui-focused':
              selectedRow,
          },
        },
      },
      // Found by the theme gallery's axe sweep (#3055): MUI's stock tooltip is a 92%-opaque
      // grey with white text, which composites below 4.5:1 on light pages. Pin it to the
      // theme's own text/background pair, which the standard already guarantees.
      MuiTooltip: {
        styleOverrides: {
          tooltip: { backgroundColor: roles.text.primary, color: roles.background.default },
          arrow: { color: roles.text.primary },
        },
      },
      MuiSnackbarContent: {
        styleOverrides: { root: { boxShadow: STOCK_SHADOWS[6] } },
      },

      // #194: honour prefers-reduced-motion (WCAG 2.3.3) globally.
      MuiCssBaseline: { styleOverrides: REDUCED_MOTION + APP_BAR_SCROLL_PADDING_CSS },
    },
  });
}
