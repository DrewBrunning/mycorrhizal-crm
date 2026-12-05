import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider, useSnackbar } from './SnackbarContext';

afterEach(() => {
  cleanup();
  vi.useRealTimers();
});

function Probe() {
  const { showError, showSuccess } = useSnackbar();
  return (
    <>
      <button type="button" onClick={() => showError('Save failed')}>
        fail
      </button>
      <button type="button" onClick={() => showSuccess('Saved')}>
        succeed
      </button>
    </>
  );
}

function renderProbe() {
  return render(
    <SnackbarProvider>
      <Probe />
    </SnackbarProvider>,
  );
}

test('an error stays visible well past the old eight-second timeout (#3238)', () => {
  vi.useFakeTimers();
  renderProbe();

  act(() => screen.getByText('fail').click());
  expect(screen.getByText('Save failed')).toBeInTheDocument();

  act(() => {
    vi.advanceTimersByTime(60_000);
  });
  expect(screen.getByText('Save failed')).toBeInTheDocument();
});

test('success still hides after its four-second duration (#3238)', () => {
  vi.useFakeTimers();
  renderProbe();

  act(() => screen.getByText('succeed').click());
  expect(screen.getByText('Saved')).toBeInTheDocument();

  act(() => {
    vi.advanceTimersByTime(4000);
  });
  act(() => {
    vi.advanceTimersByTime(1000);
  });
  expect(screen.queryByText('Saved')).not.toBeInTheDocument();
});

test('the error close button is keyboard-reachable with an accessible name (#3238)', () => {
  vi.useFakeTimers();
  renderProbe();

  act(() => screen.getByText('fail').click());
  const close = screen.getByRole('button', { name: 'Close' });
  close.focus();
  expect(close).toHaveFocus();

  act(() => {
    fireEvent.keyDown(close, { key: 'Escape' });
  });
  act(() => {
    vi.advanceTimersByTime(1000);
  });
  expect(screen.queryByText('Save failed')).not.toBeInTheDocument();
});
