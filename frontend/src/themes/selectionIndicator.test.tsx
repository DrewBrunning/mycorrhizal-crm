// #3100: a selected row is marked by more than colour (WCAG 1.4.1). Selected
// MenuItem, ListItemButton and TableRow paint the theme's opaque
// action.selected colour and a 3px inline-start bar in primary.main. The bar is
// a border-inline-start (forced-colours mode drops box-shadows), and the
// padding compensates so the content does not shift when a row is selected.
import {
  Autocomplete,
  ListItemButton,
  MenuItem,
  MenuList,
  Table,
  TableBody,
  TableCell,
  TableRow,
  TextField,
  ToggleButton,
  ToggleButtonGroup,
} from '@mui/material';
import { ThemeProvider } from '@mui/material/styles';
import { cleanup, render, screen } from '@testing-library/react';
import type { ReactElement } from 'react';
import { afterEach, expect, test } from 'vitest';
import { buildThemeFor, getThemeDefinition } from './index';

afterEach(cleanup);

const rgb = (hex: string): string => {
  const [r, g, b] = [1, 3, 5].map((i) => Number.parseInt(hex.slice(i, i + 2), 16));
  return `rgb(${r}, ${g}, ${b})`;
};

/** The declarations of every stylesheet rule that applies to `el`. */
function declaredFor(el: Element): string {
  const out: string[] = [];
  for (const sheet of Array.from(document.styleSheets)) {
    for (const rule of Array.from(sheet.cssRules)) {
      if (!(rule instanceof CSSStyleRule)) continue;
      try {
        if (el.matches(rule.selectorText)) out.push(rule.cssText);
      } catch {
        // A selector jsdom cannot parse (e.g. a vendor pseudo-class) never matches.
      }
    }
  }
  return out.join('\n');
}

/** Where the content starts: the inline-start border plus the inline-start padding. */
const contentOffset = (el: Element): number => {
  const s = getComputedStyle(el);
  return (
    Number.parseFloat(s.getPropertyValue('border-inline-start-width') || '0') +
    Number.parseFloat(s.paddingLeft || '0')
  );
};

type SelectionTokens = { action?: { selected?: string } };

const CASES: Array<[string, 'light' | 'dark']> = [
  ['professional', 'light'],
  ['graphite', 'dark'],
];

const COMPONENTS: Array<[string, (selected: boolean, label: string) => ReactElement]> = [
  [
    'MenuItem',
    (selected, label) => (
      <MenuList>
        <MenuItem selected={selected}>{label}</MenuItem>
      </MenuList>
    ),
  ],
  [
    'ListItemButton',
    (selected, label) => <ListItemButton selected={selected}>{label}</ListItemButton>,
  ],
  [
    'TableRow',
    (selected, label) => (
      <Table>
        <TableBody>
          <TableRow selected={selected} data-testid={label}>
            <TableCell>{label}</TableCell>
          </TableRow>
        </TableBody>
      </Table>
    ),
  ],
];

const host = (label: string): Element => {
  const byId = screen.queryByTestId(label);
  if (byId) return byId;
  const text = screen.getByText(label);
  return text.closest('.MuiMenuItem-root, .MuiListItemButton-root') ?? text;
};

for (const [id, mode] of CASES) {
  for (const [name, make] of COMPONENTS) {
    test(`a selected ${name} shows the inline-start bar and the selected colour (${id} ${mode})`, () => {
      const theme = buildThemeFor(id, mode);
      const roles = getThemeDefinition(id).tokens[mode];
      const selectedToken = (roles as unknown as SelectionTokens).action?.selected;
      render(
        <ThemeProvider theme={theme}>
          {make(true, 'Chosen')}
          {make(false, 'Other')}
        </ThemeProvider>,
      );
      const chosen = host('Chosen');
      const other = host('Other');
      const s = getComputedStyle(chosen);

      expect(selectedToken, `${id}/${mode} has no generated action.selected`).toMatch(
        /^#[0-9A-Fa-f]{6}$/,
      );
      expect(s.backgroundColor).toBe(rgb(selectedToken ?? '#000000'));

      expect(s.getPropertyValue('border-inline-start-width')).toBe('3px');
      expect(s.getPropertyValue('border-inline-start-style')).toBe('solid');
      expect(s.getPropertyValue('border-inline-start-color')).toBe(rgb(roles.primary.main));
      // jsdom aliases border-left onto the logical property, so read the source:
      // the bar must be declared as border-inline-start (not border-left or a shadow).
      expect(declaredFor(chosen)).toMatch(/border-inline-start/);

      // Selecting a row does not move its content.
      expect(contentOffset(chosen)).toBe(contentOffset(other));
    });
  }
}

// The same cue on the two controls the row helper above does not cover: an
// Autocomplete option (inline-start bar, like a row) and a ToggleButton (2px
// bottom border in primary.main, its padding giving the extra pixel back so the
// group's height does not change).
for (const [id, mode] of CASES) {
  test(`a selected Autocomplete option shows the inline-start bar (${id} ${mode})`, () => {
    const theme = buildThemeFor(id, mode);
    const roles = getThemeDefinition(id).tokens[mode];
    const selectedToken = (roles as unknown as SelectionTokens).action?.selected;
    render(
      <ThemeProvider theme={theme}>
        <Autocomplete
          open
          options={['Chosen', 'Other']}
          value="Chosen"
          renderInput={(params) => <TextField {...params} label="Pick" />}
        />
      </ThemeProvider>,
    );
    const chosen = screen.getByRole('option', { name: 'Chosen' });
    const other = screen.getByRole('option', { name: 'Other' });
    expect(chosen.getAttribute('aria-selected')).toBe('true');
    const s = getComputedStyle(chosen);
    expect(s.backgroundColor).toBe(rgb(selectedToken ?? '#000000'));
    expect(s.getPropertyValue('border-inline-start-width')).toBe('3px');
    expect(s.getPropertyValue('border-inline-start-color')).toBe(rgb(roles.primary.main));
    expect(declaredFor(chosen)).toMatch(/border-inline-start/);
    expect(contentOffset(chosen)).toBe(contentOffset(other));
  });

  for (const size of ['small', 'medium'] as const) {
    test(`a selected ${size} ToggleButton has a 2px primary bottom border at the same height (${id} ${mode})`, () => {
      const theme = buildThemeFor(id, mode);
      const roles = getThemeDefinition(id).tokens[mode];
      const selectedToken = (roles as unknown as SelectionTokens).action?.selected;
      render(
        <ThemeProvider theme={theme}>
          <ToggleButtonGroup exclusive color="primary" size={size} value="chosen">
            <ToggleButton value="chosen">Chosen</ToggleButton>
            <ToggleButton value="other">Other</ToggleButton>
          </ToggleButtonGroup>
        </ThemeProvider>,
      );
      const chosen = getComputedStyle(screen.getByRole('button', { name: 'Chosen' }));
      const other = getComputedStyle(screen.getByRole('button', { name: 'Other' }));
      expect(chosen.backgroundColor).toBe(rgb(selectedToken ?? '#000000'));
      expect(chosen.borderBottomWidth).toBe('2px');
      expect(chosen.borderBottomColor).toBe(rgb(roles.primary.main));
      // The label on the selected tint is primary.main (color="primary"); the
      // standard checks that pair on action.selected.
      expect(chosen.color).toBe(rgb(roles.primary.main));
      const height = (cs: CSSStyleDeclaration) =>
        Number.parseFloat(cs.paddingTop) +
        Number.parseFloat(cs.paddingBottom) +
        Number.parseFloat(cs.borderTopWidth) +
        Number.parseFloat(cs.borderBottomWidth);
      expect(height(chosen)).toBe(height(other));
    });
  }
}
