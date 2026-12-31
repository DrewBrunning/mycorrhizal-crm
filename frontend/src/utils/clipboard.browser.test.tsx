import { Button, Dialog } from '@mui/material';
import { cleanup, render } from '@testing-library/react';
import { afterEach, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { copyToClipboard } from './clipboard';

// Issue #4436: only a real browser can show what execCommand('copy') takes when
// MUI's focus trap pulls focus out of the fallback textarea.
afterEach(() => {
  cleanup();
  Reflect.deleteProperty(navigator, 'clipboard');
});

test('without navigator.clipboard, a dialog button copies the text the user can paste', async () => {
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
  let result: Promise<boolean> | undefined;
  render(
    <Dialog open>
      <Button
        onClick={() => {
          result = copyToClipboard('s3cret');
        }}
      >
        Copy
      </Button>
      <input aria-label="Paste here" />
    </Dialog>,
  );

  await userEvent.click(page.getByRole('button', { name: 'Copy' }));
  expect(await result).toBe(true);

  await userEvent.click(page.getByLabelText('Paste here'));
  await userEvent.paste();
  await expect.element(page.getByLabelText('Paste here')).toHaveValue('s3cret');
});
