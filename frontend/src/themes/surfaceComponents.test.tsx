import { Button, Card, CardContent } from '@mui/material';
import { ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { buildThemeFor } from './index';

afterEach(cleanup);

const hexToRgb = (hex: string): string => {
  const [r, g, b] = [1, 3, 5].map((i) => Number.parseInt(hex.slice(i, i + 2), 16));
  return `rgb(${r}, ${g}, ${b})`;
};

// #3047 follow-up: the rendered components, not only the theme object, must use
// the raised surface and the flat control elevation.
test('a Card matches the panel surface and has no shadow', () => {
  const theme = buildThemeFor('mycorrhizal', 'light');
  render(
    <ThemeProvider theme={theme}>
      <Card data-testid="card">
        <CardContent>Content</CardContent>
      </Card>
    </ThemeProvider>,
  );
  const card = screen.getByTestId('card');
  const style = getComputedStyle(card);
  expect(style.backgroundColor).toBe(hexToRgb(theme.palette.surface.raised));
  expect(style.borderTopWidth).toBe('1px');
  expect(style.borderTopStyle).toBe('solid');
  // jsdom serialises a flat shadow as "currentcolor none"; either spelling
  // means MUI's elevation did not apply.
  expect(style.boxShadow).toContain('none');
});

test('a contained button is flat', () => {
  render(
    <ThemeProvider theme={buildThemeFor('mycorrhizal', 'light')}>
      <Button variant="contained">Add contact</Button>
    </ThemeProvider>,
  );
  expect(getComputedStyle(screen.getByRole('button', { name: 'Add contact' })).boxShadow).toBe(
    'none',
  );
});
