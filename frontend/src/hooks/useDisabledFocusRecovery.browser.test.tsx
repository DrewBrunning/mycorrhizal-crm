import { Button, DialogActions, TextField } from '@mui/material';
import { cleanup, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, expect, test } from 'vitest';
import { userEvent } from 'vitest/browser';
import AppDialog from '../components/AppDialog';
import { useDisabledFocusRecovery } from './useDisabledFocusRecovery';

// Real-browser tier (issue #4579): only a real engine drops focus from a
// disabled control by itself, and MUI's focus trap then moves it in its own
// time. jsdom can only imitate both.
afterEach(cleanup);

let settle: () => void = () => {};

function FormDialog() {
  useDisabledFocusRecovery();
  const [busy, setBusy] = useState(false);
  const run = () => {
    setBusy(true);
    settle = () => setBusy(false);
  };
  return (
    <AppDialog open>
      <TextField label="Name" disabled={busy} />
      <DialogActions>
        <Button disabled={busy} onClick={run}>
          Save
        </Button>
      </DialogActions>
    </AppDialog>
  );
}

test('a dialog footer button pressed from the keyboard gets focus back', async () => {
  render(<FormDialog />);
  const save = screen.getByRole('button', { name: 'Save' });
  save.focus();
  await userEvent.keyboard('{Enter}');

  await expect.element(save).toBeDisabled();
  await expect.element(save).not.toHaveFocus();
  settle();

  await expect.element(save).toHaveFocus();
});
