import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import i18n from '../i18n/config';
import { silenceAppConsoleErrors } from '../testSupport/consoleErrors';
import ErrorBoundary from './ErrorBoundary';

// This codebase's vitest setup does not auto-cleanup between tests.
let consoleError: ReturnType<typeof silenceAppConsoleErrors>;
afterEach(async () => {
  cleanup();
  vi.restoreAllMocks();
  await i18n.changeLanguage('en');
});

// A child that throws on render, controlled by a prop, so a test can
// exercise capture and then recovery without re-rendering the boundary.
function Bomb({ shouldThrow }: { shouldThrow: boolean }) {
  if (shouldThrow) {
    throw new Error('boom');
  }
  return <div>healthy content</div>;
}

function stubLocation() {
  Object.defineProperty(window, 'location', {
    writable: true,
    configurable: true,
    value: { href: 'http://localhost/', reload: vi.fn(), assign: vi.fn() },
  });
  return window.location as Location & { reload: ReturnType<typeof vi.fn> };
}

beforeEach(() => {
  // React logs every caught render error; the boundary also logs in
  // componentDidCatch. Neither should leak into the test output.
  consoleError = silenceAppConsoleErrors();
});

test('renders its children when nothing throws', () => {
  render(
    <ErrorBoundary name="ContactsList">
      <Bomb shouldThrow={false} />
    </ErrorBoundary>,
  );

  expect(screen.getByText('healthy content')).toBeInTheDocument();
  expect(screen.queryByText(/Oops! Something went wrong/)).not.toBeInTheDocument();
});

test('captures a render error, renders the fallback UI, and reports it via onError', () => {
  const onError = vi.fn();

  render(
    <ErrorBoundary name="PrepView" onError={onError}>
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('Oops! Something went wrong')).toBeInTheDocument();
  expect(
    screen.getByText(
      'We encountered an unexpected error. Please try refreshing the page or return to the home page.',
    ),
  ).toBeInTheDocument();
  // The component name is diagnostic context for the log, not visible copy.
  expect(screen.queryByText(/PrepView/)).not.toBeInTheDocument();
  const logged = consoleError.mock.calls.map((call) => call.map(String).join(' '));
  expect(logged.some((line) => line.includes('PrepView'))).toBe(true);
  expect(onError).toHaveBeenCalledTimes(1);
  expect(onError.mock.calls[0][0]).toBeInstanceOf(Error);
  expect(onError.mock.calls[0][0].message).toBe('boom');
  expect(screen.queryByText('healthy content')).not.toBeInTheDocument();
});

test('renders the fallback in the active locale', async () => {
  await i18n.changeLanguage('de');

  render(
    <ErrorBoundary name="PrepView">
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('Hoppla! Etwas ist schiefgelaufen')).toBeInTheDocument();
  expect(
    screen.getByText(
      'Es ist ein unerwarteter Fehler aufgetreten. Bitte laden Sie die Seite neu oder kehren Sie zur Startseite zurück.',
    ),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Erneut versuchen' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Seite neu laden' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Zur Startseite' })).toBeInTheDocument();
});

test('falls back to the English default text when a translation is missing', async () => {
  await i18n.changeLanguage('de');
  const translate = i18n.t.bind(i18n);
  vi.spyOn(i18n, 't').mockImplementation(((key: string, options?: Record<string, unknown>) => {
    if (key.startsWith('errorBoundary.')) {
      return options?.defaultValue;
    }
    return translate(key as never, options as never);
  }) as unknown as typeof i18n.t);

  render(
    <ErrorBoundary>
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('Oops! Something went wrong')).toBeInTheDocument();
  expect(
    screen.getByText(
      'We encountered an unexpected error. Please try refreshing the page or return to the home page.',
    ),
  ).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Reload page' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Go home' })).toBeInTheDocument();
  expect(screen.queryByText('errorBoundary.title')).not.toBeInTheDocument();
});

test('still prefers a custom errorMessage override in a translated locale', async () => {
  await i18n.changeLanguage('de');

  render(
    <ErrorBoundary errorMessage="Eigene Fehlermeldung">
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('Eigene Fehlermeldung')).toBeInTheDocument();
  expect(screen.queryByText(/unerwarteter Fehler/)).not.toBeInTheDocument();
});

test('renders a custom fallback when one is provided', () => {
  render(
    <ErrorBoundary fallback={<div>custom fallback</div>}>
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('custom fallback')).toBeInTheDocument();
  expect(screen.queryByText('Oops! Something went wrong')).not.toBeInTheDocument();
});

test('shows the error details when showDetails is enabled', () => {
  render(
    <ErrorBoundary showDetails name="PrepView" errorMessage="Failed to load the prep view">
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  expect(screen.getByText('Error Details (Development Only)')).toBeInTheDocument();
  expect(screen.getByText(/Error: boom/)).toBeInTheDocument();
  expect(screen.getByText('Failed to load the prep view')).toBeInTheDocument();
});

test('Try again resets the boundary and re-renders children that stopped throwing', () => {
  const { rerender } = render(
    <ErrorBoundary name="PrepView">
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );
  expect(screen.getByText('Oops! Something went wrong')).toBeInTheDocument();

  // A plain re-render with fixed children does NOT clear the boundary state.
  rerender(
    <ErrorBoundary name="PrepView">
      <Bomb shouldThrow={false} />
    </ErrorBoundary>,
  );
  expect(screen.getByText('Oops! Something went wrong')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
  expect(screen.getByText('healthy content')).toBeInTheDocument();
  expect(screen.queryByText('Oops! Something went wrong')).not.toBeInTheDocument();
});

test('remounting the boundary with a fresh key restores normal rendering without a manual reset', () => {
  const { rerender } = render(
    <ErrorBoundary name="PrepView">
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );
  expect(screen.getByText('Oops! Something went wrong')).toBeInTheDocument();

  rerender(
    <ErrorBoundary key="fresh-boundary" name="PrepView">
      <Bomb shouldThrow={false} />
    </ErrorBoundary>,
  );

  expect(screen.getByText('healthy content')).toBeInTheDocument();
  expect(screen.queryByText('Oops! Something went wrong')).not.toBeInTheDocument();
});

test('Reload page reloads the page and Go home navigates to the root', () => {
  const location = stubLocation();

  render(
    <ErrorBoundary>
      <Bomb shouldThrow />
    </ErrorBoundary>,
  );

  fireEvent.click(screen.getByRole('button', { name: 'Reload page' }));
  expect(location.reload).toHaveBeenCalledTimes(1);

  fireEvent.click(screen.getByRole('button', { name: 'Go home' }));
  expect(location.href).toBe('/');
});
