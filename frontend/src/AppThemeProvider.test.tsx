import { Alert, Autocomplete, TablePagination, TextField } from '@mui/material';
import { useTheme } from '@mui/material/styles';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import { AppThemeProvider, useThemePreference } from './AppThemeProvider';
import i18n from './i18n/config';
import * as safeStorage from './utils/safeStorage';

// #1787: MUI's component strings are theme options fragments, not i18next
// keys. These tests render real MUI components under AppThemeProvider so a
// regression in the locale wiring (or a theme memo that ignores the language)
// fails on the visible label, not on an internal object shape.
afterEach(async () => {
  cleanup();
  window.localStorage.removeItem('themePreference');
  await i18n.changeLanguage('en');
});

function ThemeProbe() {
  const theme = useTheme();
  return (
    <>
      {/* Autocomplete's clear button only renders while the input is
          hovered/focused, so pin the theme value that feeds its aria-label. */}
      <span data-testid="mui-clear-text">
        {theme.components?.MuiAutocomplete?.defaultProps?.clearText as string | undefined}
      </span>
      <TablePagination
        component="div"
        count={10}
        page={0}
        rowsPerPage={10}
        onPageChange={() => {}}
        onRowsPerPageChange={() => {}}
      />
      <Autocomplete
        options={['Ada']}
        value="Ada"
        renderInput={(params) => <TextField {...params} label="Contact" />}
      />
      <Alert onClose={() => {}}>Message</Alert>
    </>
  );
}

const LABELS = [
  ['de', 'Zeilen pro Seite:', 'Leeren', 'Öffnen', 'Schließen'],
  ['es', 'Filas por página:', 'Limpiar', 'Abierto', 'Cerrar'],
  ['fr', 'Lignes par page :', 'Vider', 'Ouvrir', 'Fermer'],
  ['it', 'Righe per pagina:', 'Svuota', 'Apri', 'Chiudi'],
] as const;

test.each(LABELS)(
  'renders MUI built-in labels in %s while the app language is active',
  async (language, rowsPerPage, clear, open, close) => {
    await i18n.changeLanguage(language);
    render(
      <AppThemeProvider>
        <ThemeProbe />
      </AppThemeProvider>,
    );

    expect(await screen.findByText(rowsPerPage)).toBeInTheDocument();
    expect(screen.getByTestId('mui-clear-text')).toHaveTextContent(clear);
    expect(screen.getByRole('button', { name: open })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: close })).toBeInTheDocument();
  },
);

test('recreates the theme and MUI labels when the language changes', async () => {
  await i18n.changeLanguage('en');
  render(
    <AppThemeProvider>
      <ThemeProbe />
    </AppThemeProvider>,
  );
  expect(await screen.findByText('Rows per page:')).toBeInTheDocument();

  await i18n.changeLanguage('fr');

  expect(await screen.findByText('Lignes par page :')).toBeInTheDocument();
  expect(screen.queryByText('Rows per page:')).not.toBeInTheDocument();
});

test('uses the dark theme when the stored preference is dark', async () => {
  window.localStorage.setItem('themePreference', 'dark');

  function ModeProbe() {
    const theme = useTheme();
    return <span data-testid="palette-mode">{theme.palette.mode}</span>;
  }

  render(
    <AppThemeProvider>
      <ModeProbe />
    </AppThemeProvider>,
  );

  expect(await screen.findByTestId('palette-mode')).toHaveTextContent('dark');
});

test('an unsupported language falls back to English MUI labels', async () => {
  await i18n.changeLanguage('pt');
  render(
    <AppThemeProvider>
      <ThemeProbe />
    </AppThemeProvider>,
  );

  expect(await screen.findByText('Rows per page:')).toBeInTheDocument();
});

// #2363: without `color-scheme` the browser draws light scrollbar tracks and
// form controls in dark mode. CssBaseline's enableColorScheme emits it on <html>.
function injectedCss(): string {
  return Array.from(document.querySelectorAll('style'))
    .map((s) => s.textContent ?? '')
    .join('\n');
}

// Light runs first on purpose: emotion's cache keeps earlier rules in the
// document, so a leftover dark rule must not be able to satisfy the light case.
test.each([
  ['light', 'light'],
  ['dark', 'dark'],
])('declares color-scheme %s on the root when the preference is %s', async (preference, scheme) => {
  window.localStorage.setItem('themePreference', preference);

  render(
    <AppThemeProvider>
      <span data-testid="child" />
    </AppThemeProvider>,
  );

  await screen.findByTestId('child');
  expect(injectedCss().replace(/\s+/g, '')).toContain(`color-scheme:${scheme}`);
});

test('renders and changes preference when storage access throws (#4135)', () => {
  const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
    throw new DOMException('blocked', 'SecurityError');
  });
  const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('blocked', 'SecurityError');
  });
  function Probe() {
    const { preference, setPreference } = useThemePreference();
    return (
      <>
        <span data-testid="preference">{preference}</span>
        <button type="button" onClick={() => setPreference('dark')}>
          dark
        </button>
      </>
    );
  }
  try {
    render(
      <AppThemeProvider>
        <Probe />
      </AppThemeProvider>,
    );
    expect(screen.getByTestId('preference')).toHaveTextContent('system');
    fireEvent.click(screen.getByRole('button', { name: 'dark' }));
    expect(screen.getByTestId('preference')).toHaveTextContent('dark');
  } finally {
    getItem.mockRestore();
    setItem.mockRestore();
    safeStorage.removeItem('themePreference');
    safeStorage.removeItem('themeId');
  }
});

test('follows system colour-scheme changes when matchMedia supports events (#4135)', () => {
  let changeHandler: ((event: MediaQueryListEvent) => void) | null = null;
  const original = window.matchMedia;
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: (_event: string, handler: (event: MediaQueryListEvent) => void) => {
      changeHandler = handler;
    },
    removeEventListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia;
  function ModeProbe() {
    const { mode } = useThemePreference();
    return <span data-testid="mode">{mode}</span>;
  }
  try {
    render(
      <AppThemeProvider>
        <ModeProbe />
      </AppThemeProvider>,
    );
    expect(screen.getByTestId('mode')).toHaveTextContent('light');
    act(() => changeHandler?.({ matches: true } as MediaQueryListEvent));
    expect(screen.getByTestId('mode')).toHaveTextContent('dark');
  } finally {
    window.matchMedia = original;
  }
});
