import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useState } from 'react';
import { createMemoryRouter, RouterProvider } from 'react-router';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import AddNoteDialog from './AddNoteDialog';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  // Issue #557: AddNoteDialog persists a draft to sessionStorage while
  // dirty. jsdom's sessionStorage is shared across tests in this file, so a
  // draft left behind by one test would otherwise leak into the next test's
  // fresh render.
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

function mockFetchByUrl(handlers: Record<string, () => unknown>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      for (const [pattern, respond] of Object.entries(handlers)) {
        if (url.includes(pattern)) {
          return { ok: true, json: async () => respond() };
        }
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

const contactsResponse = () => ({
  contacts: [
    { ID: 5, uid: 'uid-5', firstname: 'Alice', lastname: 'Anderson' },
    { ID: 6, uid: 'uid-6', firstname: 'Bob', lastname: 'Brown' },
  ],
  next_cursor: '',
  limit: 40,
});

function renderDialog(props: Partial<React.ComponentProps<typeof AddNoteDialog>> = {}) {
  const defaults: React.ComponentProps<typeof AddNoteDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  return render(
    <SnackbarProvider>
      <DateFormatProvider>
        <AddNoteDialog {...defaults} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
}

// T7: AddNoteDialog renders the contact Autocomplete for optional assignment
// at creation time.
test('renders contact autocomplete for assigning a contact at creation', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <AddNoteDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn().mockResolvedValue(undefined)}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  // The contact Autocomplete placeholder is rendered
  await waitFor(() => {
    expect(screen.getByPlaceholderText('Search contacts...')).toBeDefined();
  });

  // Content and date fields exist
  expect(screen.getByLabelText('Content *')).toBeDefined();
  expect(screen.getByLabelText('Date')).toBeDefined();

  // Save and cancel buttons exist
  expect(screen.getByText('Save')).toBeDefined();
  expect(screen.getByText('Cancel')).toBeDefined();
});

// T7b: Dialog title is present.
test('renders the dialog title', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });

  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <AddNoteDialog
          open={true}
          onClose={vi.fn()}
          onSave={vi.fn().mockResolvedValue(undefined)}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );

  await waitFor(() => {
    expect(screen.getByText('Add note')).toBeDefined();
  });
});

// Issue #557: Cancel on a clean (untouched) form closes immediately -- no
// confirmation for a form with nothing to lose.
test('cancel with no content closes immediately, without a confirmation prompt', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onClose = vi.fn();
  renderDialog({ onClose });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  fireEvent.click(screen.getByText('Cancel'));

  expect(onClose).toHaveBeenCalledTimes(1);
  expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument();
});

// Issue #557 item 3: a dirty note is not silently discarded on Cancel.
test('cancel with typed content asks for confirmation before discarding', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onClose = vi.fn();
  renderDialog({ onClose });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  fireEvent.change(screen.getByLabelText('Content *'), {
    target: { value: 'Called to check in, all is well.' },
  });
  fireEvent.click(screen.getByText('Cancel'));

  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();

  // "Keep editing" backs out without losing what was typed.
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() =>
    expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument(),
  );
  expect(onClose).not.toHaveBeenCalled();
  expect(screen.getByLabelText('Content *')).toHaveValue('Called to check in, all is well.');

  // Confirming the discard actually closes.
  fireEvent.click(screen.getByText('Cancel'));
  fireEvent.click(screen.getByRole('button', { name: 'Discard' }));
  expect(onClose).toHaveBeenCalledTimes(1);
});

// Issue #557 item 4: a draft persisted to sessionStorage turns a killed tab
// or a crash-and-retry into an interruption, not a loss. This simulates that
// by unmounting (losing all in-memory React state, the same as a fresh page
// load) and re-rendering a fresh instance of the dialog.
test('a dirty draft survives an unmount/remount (tab close, crash recovery)', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const { unmount } = renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  fireEvent.change(screen.getByLabelText('Content *'), {
    target: { value: 'Draft note content' },
  });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toHaveValue('Draft note content'));

  unmount();

  renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Content *')).toHaveValue('Draft note content'));
});

// A successful save must not leave a stale draft behind to reappear the next
// time the dialog opens.
test('a successful save clears the draft', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onSave = vi.fn().mockResolvedValue(undefined);
  const { unmount } = renderDialog({ onSave });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'Saved note' } });
  fireEvent.click(screen.getByText('Save'));
  await waitFor(() => expect(onSave).toHaveBeenCalled());

  unmount();

  renderDialog();
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());
  expect(screen.getByLabelText('Content *')).toHaveValue('');
});

// Issue #805: with the app on a data router, a dirty note also guards *in-app
// route navigation* -- the blocker intercepts a drawer link / programmatic
// navigate / browser Back and asks before discarding, mirroring the
// Cancel/Escape path. These render the dialog under a real data router so the
// blocker machinery exists.
describe('AddNoteDialog in-app route navigation guard (issue #805)', () => {
  const draftKey = 'mycorrhizal:draft:note-dialog:unassigned';

  function renderDialogInRouter() {
    const onClose = vi.fn();
    const router = createMemoryRouter(
      [
        {
          path: '/notes',
          element: (
            <AddNoteDialog open onClose={onClose} onSave={vi.fn().mockResolvedValue(undefined)} />
          ),
        },
        { path: '/contacts', element: <div>contacts page</div> },
      ],
      { initialEntries: ['/notes'] },
    );
    render(
      <SnackbarProvider>
        <DateFormatProvider>
          <RouterProvider router={router} />
        </DateFormatProvider>
      </SnackbarProvider>,
    );
    return { router, onClose };
  }

  async function typeDirtyNote() {
    await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText('Content *'), {
      target: { value: 'A note I have not saved yet.' },
    });
    await waitFor(() =>
      expect(screen.getByLabelText('Content *')).toHaveValue('A note I have not saved yet.'),
    );
  }

  test('in-app navigation away from a dirty note is suspended and asks before discarding', async () => {
    mockFetchByUrl({ '/contacts?': contactsResponse });
    const { router } = renderDialogInRouter();
    await typeDirtyNote();
    expect(sessionStorage.getItem(draftKey)).not.toBeNull();

    // Simulate the browser Back button / a programmatic in-app navigation
    // while the dirty dialog is open.
    await act(async () => {
      void router.navigate('/contacts');
    });

    expect(router.state.location.pathname).toBe('/notes');
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
    expect(screen.getByLabelText('Content *')).toHaveValue('A note I have not saved yet.');
  });

  test('Keep editing cancels the navigation and leaves the draft intact', async () => {
    mockFetchByUrl({ '/contacts?': contactsResponse });
    const { router, onClose } = renderDialogInRouter();
    await typeDirtyNote();

    await act(async () => {
      void router.navigate('/contacts');
    });
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));

    expect(router.state.location.pathname).toBe('/notes');
    await waitFor(() => expect(screen.queryByText('Discard unsaved changes?')).toBeNull());
    expect(onClose).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Content *')).toHaveValue('A note I have not saved yet.');
    expect(sessionStorage.getItem(draftKey)).not.toBeNull();
  });

  test('Discard closes the dialog, clears the draft, and lets the navigation through', async () => {
    mockFetchByUrl({ '/contacts?': contactsResponse });
    const { router, onClose } = renderDialogInRouter();
    await typeDirtyNote();

    await act(async () => {
      void router.navigate('/contacts');
    });
    expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Discard' }));

    await waitFor(() => expect(router.state.location.pathname).toBe('/contacts'));
    expect(onClose).toHaveBeenCalledTimes(1);
    // A navigation discard is a real discard -- the draft must not reappear
    // the next time the dialog opens.
    expect(sessionStorage.getItem(draftKey)).toBeNull();
  });

  test('a clean note does not block navigation', async () => {
    mockFetchByUrl({ '/contacts?': contactsResponse });
    const { router } = renderDialogInRouter();
    await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

    await act(async () => {
      void router.navigate('/contacts');
    });

    expect(router.state.location.pathname).toBe('/contacts');
    expect(screen.queryByText('Discard unsaved changes?')).toBeNull();
  });
});

// Issue #1294: the Web Share Target prefills the content; a stale session
// draft must not win over it, and nothing is saved until the user taps Save.
test('initialContent prefills the content and beats a stale session draft', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  sessionStorage.setItem(
    'mycorrhizal:draft:note-dialog:unassigned',
    JSON.stringify({ content: 'old draft', date: '2026-01-01', selectedContact: null }),
  );
  const onSave = vi.fn().mockResolvedValue(undefined);
  renderDialog({ initialContent: 'shared text', onSave });

  await waitFor(() => {
    expect((screen.getByLabelText('Content *') as HTMLTextAreaElement).value).toBe('shared text');
  });
  expect(onSave).not.toHaveBeenCalled();
});
test('uploads picked photos after the note is created', async () => {
  const calls: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string }) => {
      calls.push(`${options?.method ?? 'GET'} ${url}`);
      if (url.includes('/contacts?')) {
        return { ok: true, json: async () => contactsResponse() };
      }
      if (url.includes('/notes/9/images')) {
        return { ok: true, json: async () => ({ image: { id: 9, note_id: 9 } }) };
      }
      if (url.endsWith('/notes') && options?.method === 'POST') {
        return { ok: true, json: async () => ({ ID: 9, content: 'hi', date: '2026-01-01' }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  renderDialog({ onSave });
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeDefined());

  const file = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [file] } });
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'hi' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(calls.some((c) => c.includes('/notes/9/images'))).toBe(true));
});

// ADR 0040 decision 11 (issue #2004): an image-only note is created empty with
// awaiting_images, then its photos upload; without text or photos it is still
// refused.
test('saves an image-only note: empty content is sent with awaitingImages and the photo uploads', async () => {
  const calls: string[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, options?: { method?: string }) => {
      calls.push(`${options?.method ?? 'GET'} ${url}`);
      if (url.includes('/contacts?')) return { ok: true, json: async () => contactsResponse() };
      if (url.includes('/notes/9/images')) {
        return { ok: true, json: async () => ({ image: { id: 9, note_id: 9 } }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  renderDialog({ onSave });

  const file = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [file] } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledWith('', expect.any(String), undefined, true));
  await waitFor(() => expect(calls.some((c) => c.includes('/notes/9/images'))).toBe(true));
});

test('refuses a note with neither text nor photos', async () => {
  mockFetchByUrl({ '/contacts?': contactsResponse });
  const onSave = vi.fn();
  renderDialog({ onSave });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  expect(await screen.findByText('Note content is required')).toBeDefined();
  expect(onSave).not.toHaveBeenCalled();
});

function renderControlledDialog(props: Partial<React.ComponentProps<typeof AddNoteDialog>> = {}) {
  const onClose = vi.fn();
  const merged: React.ComponentProps<typeof AddNoteDialog> = {
    open: true,
    onClose: vi.fn(),
    onSave: vi.fn().mockResolvedValue(undefined),
    ...props,
  };
  let changeOpen: (open: boolean) => void = () => {};
  function Wrapper() {
    const [open, setOpen] = useState(true);
    changeOpen = setOpen;
    return (
      <SnackbarProvider>
        <DateFormatProvider>
          <AddNoteDialog
            {...merged}
            open={open}
            onClose={() => {
              onClose();
              setOpen(false);
            }}
          />
        </DateFormatProvider>
      </SnackbarProvider>
    );
  }
  render(<Wrapper />);
  return {
    onClose,
    setOpen: (open: boolean) => act(() => changeOpen(open)),
  };
}

function mockNoteImageUploads(options: { failOn?: number } = {}) {
  const uploads: string[] = [];
  let attempts = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: { method?: string }) => {
      if (url.includes('/contacts?')) return { ok: true, json: async () => contactsResponse() };
      if (url.includes('/notes/9/images') && init?.method === 'POST') {
        uploads.push(url);
        attempts += 1;
        if (options.failOn === attempts) {
          return {
            ok: false,
            status: 500,
            statusText: 'Internal Server Error',
            json: async () => ({ error: { message: 'upload failed', code: 'INTERNAL_ERROR' } }),
          };
        }
        return { ok: true, json: async () => ({ image: { id: attempts, note_id: 9 } }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  return uploads;
}

// Issue #4111: a mounted dialog must start a fresh note session after closing,
// even when the parent keeps the same component instance.
test('reopening creates a fresh note', async () => {
  const uploads = mockNoteImageUploads();
  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  const { onClose, setOpen } = renderControlledDialog({ onSave });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  const firstPhoto = new File(['x'], 'first.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [firstPhoto] } });
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'First note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(uploads).toHaveLength(1));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  setOpen(true);
  await waitFor(() => expect(screen.getByLabelText('Content *')).toHaveValue(''));
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'Second note' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => expect(onSave).toHaveBeenCalledTimes(2));
  expect(onSave.mock.calls[1][0]).toBe('Second note');
  // The first note's photo is not queued again or uploaded to the old note.
  expect(uploads).toHaveLength(1);
});

// Issue #4111: a photo-only note is dirty even without text, and a successful
// save clears the queued photo for the next open.
test('image-only note is dirty and closes cleared after save', async () => {
  const uploads = mockNoteImageUploads();
  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  const { onClose, setOpen } = renderControlledDialog({ onSave });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  const photo = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [photo] } });
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
  expect(onClose).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() =>
    expect(screen.queryByText('Discard unsaved changes?')).not.toBeInTheDocument(),
  );

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onSave).toHaveBeenCalledWith('', expect.any(String), undefined, true));
  await waitFor(() => expect(uploads).toHaveLength(1));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  setOpen(true);
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());
  expect(screen.queryByText(/photo selected/i)).not.toBeInTheDocument();
});

// Issue #4111: a partly failed upload remembers the created note, locks the
// saved fields, and retries only the photo that failed.
test('two queued photos with the second failing once upload only the failed photo on retry', async () => {
  const uploads = mockNoteImageUploads({ failOn: 2 });
  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  const { onClose } = renderControlledDialog({ onSave });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  const first = new File(['x'], 'first.jpg', { type: 'image/jpeg' });
  const second = new File(['x'], 'second.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [first, second] } });
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'Two photos' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  const photosError = await screen.findByText(
    'The note was saved, but some photos could not be uploaded. Try saving again.',
  );
  expect(photosError).toBeInTheDocument();
  expect(screen.getByLabelText('Content *')).toBeDisabled();
  expect(screen.getByLabelText('Date')).toBeDisabled();
  expect(screen.getByLabelText('Assign to contact')).toBeDisabled();
  expect(uploads).toHaveLength(2);
  expect(onSave).toHaveBeenCalledTimes(1);

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
  expect(uploads).toHaveLength(3);
  expect(onSave).toHaveBeenCalledTimes(1);
});

// Issue #4111: after the note exists only the remaining photos are unsaved, so
// closing asks about those and not about the already-saved text.
test('closing after a partial save only prompts for remaining photos', async () => {
  mockNoteImageUploads({ failOn: 1 });
  const onSave = vi.fn().mockResolvedValue({ ID: 9 });
  const { onClose } = renderControlledDialog({ onSave });
  await waitFor(() => expect(screen.getByLabelText('Content *')).toBeInTheDocument());

  const photo = new File(['x'], 'photo.jpg', { type: 'image/jpeg' });
  fireEvent.change(screen.getByLabelText('Add photos'), { target: { files: [photo] } });
  fireEvent.change(screen.getByLabelText('Content *'), { target: { value: 'Saved text' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  await screen.findByText(
    'The note was saved, but some photos could not be uploaded. Try saving again.',
  );

  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  expect(screen.getByText('Discard unsaved changes?')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Discard' }));
  expect(onClose).toHaveBeenCalledTimes(1);
});
