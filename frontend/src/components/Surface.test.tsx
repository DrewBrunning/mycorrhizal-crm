import { ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { buildThemeFor } from '../themes';
import Surface from './Surface';

afterEach(cleanup);

function renderSurface(ui: React.ReactElement, mode: 'light' | 'dark' = 'light') {
  const theme = buildThemeFor('mycorrhizal', mode);
  render(<ThemeProvider theme={theme}>{ui}</ThemeProvider>);
  return theme;
}

const style = (el: HTMLElement) => getComputedStyle(el);

test('a panel renders the theme border, radius, padding and raised fill', () => {
  const theme = renderSurface(<Surface data-testid="s">content</Surface>);
  const s = style(screen.getByTestId('s'));
  expect(s.borderTopWidth).toBe('1px');
  expect(s.borderTopStyle).toBe('solid');
  expect(s.borderTopColor).toBe(hexToRgb(theme.palette.border.subtle));
  expect(s.borderTopLeftRadius).toBe(`${theme.shape.borderRadius}px`);
  expect(s.backgroundColor).toBe(hexToRgb(theme.palette.surface.raised));
  // p: { xs: 1.5, sm: 2 } -- jsdom evaluates the sm media rule as matching.
  expect([`${theme.spacing(1.5)}`, `${theme.spacing(2)}`]).toContain(s.paddingTop);
  expect(Number.parseFloat(s.paddingTop)).toBeGreaterThanOrEqual(12);
});

test('an inset uses the sunken fill', () => {
  const theme = renderSurface(
    <Surface variant="inset" data-testid="s">
      x
    </Surface>,
  );
  expect(style(screen.getByTestId('s')).backgroundColor).toBe(
    hexToRgb(theme.palette.surface.sunken),
  );
  expect(screen.getByTestId('s')).toHaveAttribute('data-surface', 'inset');
});

test('follows the theme mode', () => {
  const theme = renderSurface(<Surface data-testid="s">x</Surface>, 'dark');
  expect(style(screen.getByTestId('s')).backgroundColor).toBe(
    hexToRgb(theme.palette.surface.raised),
  );
});

test('sx overrides spacing and component swaps the element', () => {
  renderSurface(
    <Surface component="nav" aria-label="jump" sx={{ mb: 3, p: 0.5 }} data-testid="s">
      x
    </Surface>,
  );
  const el = screen.getByTestId('s');
  expect(el.tagName).toBe('NAV');
  expect(style(el).paddingTop).toBe('4px');
  expect(style(el).marginBottom).toBe('24px');
});

function hexToRgb(hex: string): string {
  const [r, g, b] = [1, 3, 5].map((i) => Number.parseInt(hex.slice(i, i + 2), 16));
  return `rgb(${r}, ${g}, ${b})`;
}
