// #3100: the opaque selection colours must not leak into components that merely
// read MUI's palette.action (a default filled Chip paints action.selected, and a
// clickable one fades on action.hover). A default Chip keeps stock MUI's look.
import { Chip, createTheme, ThemeProvider } from '@mui/material';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { buildThemeFor, THEMES } from './index';

const THEME_IDS = THEMES.map((t) => t.id);

afterEach(cleanup);

const chipBackground = (theme: ReturnType<typeof createTheme>): string => {
  render(
    <ThemeProvider theme={theme}>
      <Chip label="Plain" />
    </ThemeProvider>,
  );
  const bg = getComputedStyle(
    screen.getByText('Plain').closest('.MuiChip-root') as Element,
  ).backgroundColor;
  cleanup();
  return bg;
};

// Light themes leave the default Chip to MUI (stock grey); dark themes pin it to
// the theme's own divider colour (T62), which is not the selection colour either.
test('a default filled Chip is stock MUI (light) or the divider (dark) in every shipped theme', () => {
  expect(THEME_IDS.length).toBeGreaterThan(0);
  for (const id of THEME_IDS) {
    for (const mode of ['light', 'dark'] as const) {
      const theme = buildThemeFor(id, mode);
      const painted = chipBackground(theme);
      if (mode === 'light')
        expect(painted, `${id}/${mode}`).toBe(chipBackground(createTheme({ palette: { mode } })));
      else
        expect(painted, `${id}/${mode}`).toBe(
          chipBackground(
            createTheme(
              { palette: { mode, background: { default: theme.palette.divider } } },
              {
                components: {
                  MuiChip: {
                    variants: [
                      {
                        props: { color: 'default' },
                        style: { backgroundColor: theme.palette.divider },
                      },
                    ],
                  },
                },
              },
            ),
          ),
        );
      expect(painted, `${id}/${mode} is not the selection colour`).not.toBe(
        chipBackground(
          createTheme({
            components: {
              MuiChip: {
                styleOverrides: { root: { backgroundColor: theme.palette.selection.selected } },
              },
            },
          }),
        ),
      );
    }
  }
});

test('the selection colours are not palette.action', () => {
  for (const id of THEME_IDS) {
    const theme = buildThemeFor(id, 'light');
    const stock = createTheme({ palette: { mode: 'light' } });
    expect(theme.palette.action.selected).toBe(stock.palette.action.selected);
    expect(theme.palette.action.hover).toBe(stock.palette.action.hover);
    expect(theme.palette.selection.selected).toMatch(/^#[0-9A-Fa-f]{6}$/);
  }
});
