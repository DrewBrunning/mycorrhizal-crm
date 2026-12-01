// #3100: a selected row is marked by more than colour (WCAG 1.4.1). Selected
// MenuItem, ListItemButton and TableRow paint the theme's opaque
// action.selected colour and a 3px inline-start bar in primary.main. The bar is
// a border-inline-start (forced-colours mode drops box-shadows), and the
// padding compensates so the content does not shift when a row is selected.
import {
  ListItemButton,
  MenuItem,
  MenuList,
  Table,
  TableBody,
  TableCell,
  TableRow,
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
