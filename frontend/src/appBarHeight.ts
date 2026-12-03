/**
 * Height of the fixed app bar, per breakpoint (MUI's default `Toolbar` heights).
 *
 * One constant for everything that has to clear the bar: sticky offsets
 * (`top: APP_BAR_HEIGHT`) and the global `scroll-padding-top` in the theme's
 * CSS baseline, so that a keyboard-focused control is never scrolled to rest
 * entirely under the bar (WCAG 2.2 SC 2.4.11, #3210). The two cannot drift
 * because the CSS below is generated from the same numbers.
 */
export const APP_BAR_HEIGHT = { xs: 56, sm: 64 } as const;

/** MUI's default `sm` breakpoint, where the toolbar grows from `xs` to `sm`. */
const SM_BREAKPOINT_PX = 600;

/** Name of the custom property that carries the live app bar height. */
export const APP_BAR_HEIGHT_VAR = '--app-bar-height';

/**
 * Global CSS: publishes the bar height as a custom property and reserves it as
 * the scroll root's `scroll-padding-top`, which the browser applies to every
 * focus and `scrollIntoView` scroll. Pages with extra sticky chrome add to the
 * variable instead of replacing the padding (see `ContactDetailPage`).
 */
export const APP_BAR_SCROLL_PADDING_CSS = `
  :root { ${APP_BAR_HEIGHT_VAR}: ${APP_BAR_HEIGHT.xs}px; }
  @media (min-width: ${SM_BREAKPOINT_PX}px) {
    :root { ${APP_BAR_HEIGHT_VAR}: ${APP_BAR_HEIGHT.sm}px; }
  }
  html { scroll-padding-top: var(${APP_BAR_HEIGHT_VAR}); }
`;
