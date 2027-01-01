import { Button, DialogActions, DialogContent, TextField } from '@mui/material';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { afterEach, describe, expect, it } from 'vitest';
import AppDialog from '../components/AppDialog';
import { loseFocus, pressAndLoseFocus } from '../testSupport/focus';
import { useDisabledFocusRecovery } from './useDisabledFocusRecovery';

// Issue #4579. The request is held open until the test settles it, so focus is
// provably gone before the button comes back.
let settle: () => void = () => {};

function useHeldRequest() {
  const [busy, setBusy] = useState(false);
  const run = () => {
    setBusy(true);
    settle = () => setBusy(false);
  };
  return { busy, run };
}

function Page({ removable = false }: { removable?: boolean }) {
  useDisabledFocusRecovery();
  const { busy, run } = useHeldRequest();
  const [removed, setRemoved] = useState(false);
  return (
    <>
      {!removed && (
        <Button disabled={busy} onClick={run}>
          Save
        </Button>
      )}
      <Button>Other</Button>
      <p>Background</p>
      {removable && (
        <button type="button" onClick={() => setRemoved(true)}>
          Remove
        </button>
      )}
    </>
  );
}

function FormDialog() {
  useDisabledFocusRecovery();
  const { busy, run } = useHeldRequest();
  return (
    <AppDialog open>
      <DialogContent>
        <TextField label="Name" disabled={busy} />
      </DialogContent>
      <DialogActions>
        <Button disabled={busy} onClick={run}>
          Save
        </Button>
        <Button disabled={busy}>Cancel</Button>
      </DialogActions>
    </AppDialog>
  );
}

const finish = () => act(async () => settle());
// Recovery is deferred one macrotask, so a "nothing happens" assertion has to
// let that task run first.
const flush = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

const save = () => screen.getByRole('button', { name: 'Save' });

describe('useDisabledFocusRecovery', () => {
  afterEach(cleanup);

  it('gives a page button focus back once it is enabled again', async () => {
    render(<Page />);
    await pressAndLoseFocus(save());

    await finish();

    await waitFor(() => expect(save()).toHaveFocus());
  });

  it('gives a dialog footer button focus back from the dialog container', async () => {
    render(<FormDialog />);
    await pressAndLoseFocus(save());
    // MUI's focus trap pulls the dropped focus onto the dialog itself.
    act(() => screen.getByRole('dialog').parentElement?.focus());

    await finish();

    await waitFor(() => expect(save()).toHaveFocus());
  });

  it('gives a field focus back when the form is submitted from it', async () => {
    render(<FormDialog />);
    const field = screen.getByRole('textbox', { name: 'Name' });
    act(() => field.focus());
    fireEvent.click(save());
    await loseFocus(field);

    await finish();

    await waitFor(() => expect(field).toHaveFocus());
  });

  it('leaves focus where the user moved it while the request ran', async () => {
    render(<Page />);
    await pressAndLoseFocus(save());
    const other = screen.getByRole('button', { name: 'Other' });
    act(() => other.focus());

    await finish();
    await flush();

    expect(other).toHaveFocus();
  });

  it('does not take focus back after the user clicked elsewhere', async () => {
    render(<Page />);
    await pressAndLoseFocus(save());
    fireEvent.pointerDown(screen.getByText('Background'));

    await finish();
    await flush();

    expect(save()).not.toHaveFocus();
  });

  it('keeps waiting when the user clicks the disabled button again', async () => {
    render(<Page />);
    await pressAndLoseFocus(save());
    fireEvent.pointerDown(save());

    await finish();

    await waitFor(() => expect(save()).toHaveFocus());
  });

  it('does not focus a button that never had focus', async () => {
    render(<Page />);
    fireEvent.click(save());
    await waitFor(() => expect(save()).toBeDisabled());

    await finish();
    await flush();

    expect(document.body).toHaveFocus();
  });

  it('forgets a button that was removed instead of re-enabled', async () => {
    render(<Page removable />);
    await pressAndLoseFocus(save());
    fireEvent.click(screen.getByRole('button', { name: 'Remove' }));

    await finish();
    await flush();

    expect(document.body).toHaveFocus();
  });

  it('stops recovering once unmounted', async () => {
    function Host() {
      const [mounted, setMounted] = useState(true);
      const { busy, run } = useHeldRequest();
      return (
        <>
          {mounted && <Recovery />}
          <button type="button" onClick={() => setMounted(false)}>
            Unmount
          </button>
          <Button disabled={busy} onClick={run}>
            Save
          </Button>
        </>
      );
    }
    function Recovery() {
      useDisabledFocusRecovery();
      return null;
    }
    render(<Host />);
    fireEvent.click(screen.getByRole('button', { name: 'Unmount' }));
    await pressAndLoseFocus(save());

    await finish();
    await flush();

    expect(save()).not.toHaveFocus();
  });
});
