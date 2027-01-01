import { cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { refocusAfterDialog, useRefocusAfterFailure } from './useRefocusAfterFailure';

afterEach(cleanup);

let refocus: (target: HTMLElement | null) => void;

function Harness({ busy }: { busy: boolean }) {
  refocus = useRefocusAfterFailure(busy);
  return (
    <>
      <div className="MuiDialog-root">
        <div data-testid="dialog" tabIndex={-1}>
          <button type="button" disabled={busy}>
            Run
          </button>
        </div>
      </div>
      <div data-testid="page" tabIndex={-1}>
        <button type="button">Other</button>
      </div>
    </>
  );
}

const run = () => screen.getByRole('button', { name: 'Run' });

function finishRequestWithFocusOn(focused: () => HTMLElement | null) {
  const { rerender } = render(<Harness busy={false} />);
  refocus(run());
  rerender(<Harness busy />);
  focused()?.focus();
  rerender(<Harness busy={false} />);
}

test('takes focus back from the body once the button is enabled again', () => {
  finishRequestWithFocusOn(() => null);
  expect(run()).toHaveFocus();
});

test('takes focus back from the dialog that caught it', () => {
  finishRequestWithFocusOn(() => screen.getByTestId('dialog'));
  expect(run()).toHaveFocus();
});

test('leaves focus where the user has moved it', () => {
  finishRequestWithFocusOn(() => screen.getByRole('button', { name: 'Other' }));
  expect(screen.getByRole('button', { name: 'Other' })).toHaveFocus();
});

test('does nothing after a dialog that had no opener', () => {
  render(<Harness busy={false} />);
  refocusAfterDialog(null);
  expect(document.body).toHaveFocus();
});

test('focuses the opener once the dialog has exited', async () => {
  render(<Harness busy={false} />);
  refocusAfterDialog(run());
  await waitFor(() => expect(run()).toHaveFocus());
});
