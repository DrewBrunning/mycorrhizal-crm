import { Button, Dialog } from '@mui/material';
import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { installClipboard, restoreClipboard } from '../testSupport/clipboard';
import { copyToClipboard } from './clipboard';

// Issue #4436: one-time secrets are shown in MUI dialogs, whose focus trap takes
// focus back from a textarea appended outside the dialog. The legacy copy then
// has no selection to copy.
afterEach(() => {
  cleanup();
  restoreClipboard();
});

function renderDialog() {
  render(
    <Dialog open>
      <Button>Copy</Button>
    </Dialog>,
  );
  return screen.getByRole('button', { name: 'Copy' });
}

test('the fallback copies from inside an open dialog and gives focus back', async () => {
  const copied = installClipboard('unavailable');
  const button = renderDialog();
  button.focus();

  expect(await copyToClipboard('s3cret')).toBe(true);

  expect(copied).toEqual(['s3cret']);
  expect(document.querySelector('textarea')).toBeNull();
  expect(document.activeElement).toBe(button);
});

// Safari does not focus a clicked button, so focus is still on the dialog's own
// container, an ancestor of the role="dialog" element.
test('the fallback copies when focus is on the dialog container, not the button', async () => {
  const copied = installClipboard('unavailable');
  const button = renderDialog();
  expect(document.activeElement).not.toBe(document.body);
  expect(document.activeElement).not.toBe(button);

  expect(await copyToClipboard('s3cret')).toBe(true);

  expect(copied).toEqual(['s3cret']);
  expect(document.querySelector('textarea')).toBeNull();
});
