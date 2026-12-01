import { Box, type BoxProps } from '@mui/material';
import type { ButtonHTMLAttributes, ElementType, ReactNode } from 'react';

export type SurfaceVariant = 'panel' | 'inset';

export interface SurfaceProps extends Omit<BoxProps, 'variant'> {
  /** `panel`: raised container (cards, filter bars). `inset`: sunken well inside one. */
  variant?: SurfaceVariant;
  component?: ElementType;
  /** For `component="button"`; BoxProps cannot narrow the element type. */
  type?: ButtonHTMLAttributes<HTMLButtonElement>['type'];
  children?: ReactNode;
}

/**
 * The one bounded-container primitive (#3047): a 1px `border.subtle` edge, the
 * theme's control radius, responsive padding, and the theme's `surface.raised`
 * (panel) or `surface.sunken` (inset) fill. All values come from the theme, so
 * a theme file restyles every surface; callers adjust spacing through `sx`.
 */
const PADDING_KEYS = ['p', 'px', 'py', 'pt', 'pb', 'pl', 'pr', 'padding'];

// A caller's own padding must win at every breakpoint. Merging two sx objects
// would not do that: the default's `sm` media rule is emitted after the
// caller's plain value and overrides it, so the default is dropped instead.
function sxSetsPadding(sx: SurfaceProps['sx']): boolean {
  const items = Array.isArray(sx) ? sx : [sx];
  return items.some(
    (item) =>
      item !== null &&
      typeof item === 'object' &&
      PADDING_KEYS.some((key) => key in (item as Record<string, unknown>)),
  );
}

export default function Surface({ variant = 'panel', sx, ...rest }: SurfaceProps) {
  const defaultPadding = sxSetsPadding(sx) ? undefined : { xs: 1.5, sm: 2 };
  return (
    <Box
      data-surface={variant}
      {...rest}
      sx={[
        (theme) => ({
          border: 1,
          // Fallbacks cover a plain MUI theme (tests, Storybook-style isolation); the
          // app always renders under buildTheme, which defines the roles.
          borderColor: theme.palette.border?.subtle ?? theme.palette.divider,
          borderRadius: 1,
          p: defaultPadding,
          bgcolor:
            variant === 'panel'
              ? (theme.palette.surface?.raised ?? theme.palette.background.paper)
              : (theme.palette.surface?.sunken ?? theme.palette.action.hover),
        }),
        ...(Array.isArray(sx) ? sx : [sx]),
      ]}
    />
  );
}
