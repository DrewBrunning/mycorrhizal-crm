import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { expectNoA11yViolations } from './testSupport/axe';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import './i18n/config';
import { getCardDAVSyncScope } from './api/carddavSyncScope';
import {
  type Circle,
  type CircleListResponse,
  createCircle,
  deleteCircle,
  getCircleTimeline,
  listCircles,
  updateCircle,
} from './api/circles';
import { ApiError } from './api/client';
import {
  createTag,
  deleteTag,
  listTags,
  type Tag,
  type TagListResponse,
  updateTag,
} from './api/tags';
import CirclesTagsPage from './CirclesTagsPage';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import { UserFacingError } from './utils/userFacingError';

vi.mock('./api/carddavSyncScope', () => ({ getCardDAVSyncScope: vi.fn() }));
const getScopeMock = vi.mocked(getCardDAVSyncScope);

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  // The console-error spy installed by silenceAppConsoleErrors() must not
  // survive the test (issue #3468).
  vi.restoreAllMocks();
});

vi.mock('./api/circles', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/circles')>();
  return {
    ...actual,
    listCircles: vi.fn(),
    createCircle: vi.fn(),
    updateCircle: vi.fn(),
    deleteCircle: vi.fn(),
    getCircleTimeline: vi.fn(),
  };
});

vi.mock('./api/tags', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/tags')>();
  return {
    ...actual,
    listTags: vi.fn(),
    createTag: vi.fn(),
    updateTag: vi.fn(),
    deleteTag: vi.fn(),
  };
});

const listCirclesMock = vi.mocked(listCircles);
const createCircleMock = vi.mocked(createCircle);
const updateCircleMock = vi.mocked(updateCircle);
const deleteCircleMock = vi.mocked(deleteCircle);
const listTagsMock = vi.mocked(listTags);
const createTagMock = vi.mocked(createTag);
const updateTagMock = vi.mocked(updateTag);
const deleteTagMock = vi.mocked(deleteTag);

function circle(overrides: Partial<Circle> = {}): Circle {
  return {
    id: 'c1',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'Book Club',
    ...overrides,
  };
}

function tag(overrides: Partial<Tag> = {}): Tag {
  return {
    id: 't1',
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    name: 'VIP',
    ...overrides,
  };
}

function circlesResponse(overrides: Partial<CircleListResponse> = {}): CircleListResponse {
  return {
    circles: [circle()],
    total: 1,
    next_cursor: '',
    limit: 200,
    members: [{ id: 1, circle_id: 'c1', member_vcard_uid: 'alice-uid' }],
    ...overrides,
  };
}

function tagsResponse(overrides: Partial<TagListResponse> = {}): TagListResponse {
  return {
    tags: [tag()],
    total: 1,
    next_cursor: '',
    limit: 200,
    contacts: [{ id: 1, tag_id: 't1', contact_vcard_uid: 'alice-uid' }],
    ...overrides,
  };
}

beforeEach(() => {
  getScopeMock.mockReset();
  getScopeMock.mockResolvedValue({
    mode: 'all',
    circle_ids: [],
    default_circle_id: null,
    updated_at: null,
    in_scope_count: 0,
    total_count: 0,
    warnings: [],
  });
  listTagsMock.mockResolvedValue(tagsResponse({ tags: [], contacts: [] }));
});

function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname + location.search}</div>;
}

function renderPage(initialEntries: string[] = ['/circles']) {
  return render(
    <MemoryRouter initialEntries={initialEntries}>
      <SnackbarProvider>
        <DateFormatProvider>
          <CirclesTagsPage />
          <LocationProbe />
        </DateFormatProvider>
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

test('loads and renders circles with their member counts on the default tab', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());

  renderPage();

  expect(await screen.findByText('Book Club')).toBeInTheDocument();
  expect(screen.getByText('1 contact')).toBeInTheDocument();
  expect(listCirclesMock).toHaveBeenCalledWith({ limit: 200, include_members: true });
});

test('renders the empty state when there are no circles', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));

  renderPage();

  expect(
    await screen.findByText(
      "No circles yet. Circles group people you keep up with together — add one below, or from a contact's page.",
    ),
  ).toBeInTheDocument();
});

test('explains the difference between circles and tags on each tab', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  listTagsMock.mockResolvedValue(tagsResponse());

  renderPage();

  expect(
    await screen.findByText(
      'Circles are groups you keep up with together, like family, friends, or colleagues. A contact can belong to several.',
    ),
  ).toBeInTheDocument();

  fireEvent.click(screen.getByRole('link', { name: 'Tags' }));

  expect(
    await screen.findByText(
      'Tags are free-form labels for topics that cut across groups, like “vegan” or “book club”. A contact can have any number.',
    ),
  ).toBeInTheDocument();
});

test('a circles fetch failure surfaces an error alert and retries in place', async () => {
  listCirclesMock.mockRejectedValue(new UserFacingError('circles down'));

  renderPage();

  expect(await screen.findByText('circles down')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  await waitFor(() => expect(listCirclesMock).toHaveBeenCalledTimes(2));
});

test('the tags tab loads and renders tags with member counts, driven by the ?tab= query param', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockResolvedValue(tagsResponse());

  renderPage(['/circles?tab=tags']);

  expect(await screen.findByText('VIP')).toBeInTheDocument();
  expect(screen.getByText('1 contact')).toBeInTheDocument();
  expect(listTagsMock).toHaveBeenCalledWith({ limit: 200, include_contacts: true });
});

test('a tags fetch failure surfaces an error alert on the tags tab and retries in place', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockRejectedValue(new UserFacingError('tags down'));

  renderPage(['/circles?tab=tags']);

  expect(await screen.findByText('tags down')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  await waitFor(() => expect(listTagsMock).toHaveBeenCalledTimes(2));
});

test('clicking the Tags tab switches the view without reloading circles data again', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  listTagsMock.mockResolvedValue(tagsResponse());

  renderPage();
  await screen.findByText('Book Club');
  expect(listCirclesMock).toHaveBeenCalledTimes(1);

  fireEvent.click(screen.getByRole('link', { name: 'Tags' }));

  expect(await screen.findByText('VIP')).toBeInTheDocument();
  expect(screen.queryByText('Book Club')).toBeNull();
  // Switching tabs is a pure client-side render toggle -- the circles data
  // that's already in memory should not be re-fetched.
  expect(listCirclesMock).toHaveBeenCalledTimes(1);

  fireEvent.click(screen.getByRole('link', { name: 'Circles' }));
  expect(await screen.findByText('Book Club')).toBeInTheDocument();
});

test('creating a circle calls createCircle with the trimmed name, refreshes, and shows success', async () => {
  listCirclesMock.mockResolvedValueOnce(circlesResponse({ circles: [], members: [] }));
  createCircleMock.mockResolvedValue({
    message: 'ok',
    circle: circle({ id: 'c2', name: 'New Circle' }),
  });
  listCirclesMock.mockResolvedValueOnce(
    circlesResponse({ circles: [circle({ id: 'c2', name: 'New Circle' })] }),
  );

  renderPage();
  await screen.findByText(
    "No circles yet. Circles group people you keep up with together — add one below, or from a contact's page.",
  );

  fireEvent.change(screen.getByPlaceholderText('New circle name…'), {
    target: { value: '  New Circle  ' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));

  await waitFor(() => expect(createCircleMock).toHaveBeenCalledWith('New Circle'));
  await waitFor(() => expect(listCirclesMock).toHaveBeenCalledTimes(2));
  expect(await screen.findByText('Circle created')).toBeInTheDocument();
});

// Issue #2362 acceptance.
test('creating a circle whose name exists shows one inline error and no success toast', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [circle({ name: 'work' })] }));
  createCircleMock.mockRejectedValue(
    new ApiError('dup', 'CONFLICT', 409, undefined, undefined, 'circle_already_exists'),
  );

  renderPage();
  await screen.findByText('work');
  fireEvent.change(screen.getByPlaceholderText('New circle name…'), { target: { value: 'Work' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));

  const messages = await screen.findAllByText('A circle with this name already exists');
  expect(messages).toHaveLength(1); // inline only, not also a snackbar
  expect(screen.queryByText('Circle created')).not.toBeInTheDocument();
  expect(listCirclesMock).toHaveBeenCalledTimes(1);
});

test('a new circle appears in name order between its neighbours', async () => {
  listCirclesMock.mockResolvedValueOnce(
    circlesResponse({
      circles: [circle({ id: 'a', name: 'a' }), circle({ id: 'c', name: 'c' })],
      members: [],
    }),
  );
  createCircleMock.mockResolvedValue({ message: 'ok', circle: circle({ id: 'b', name: 'b' }) });
  // The server lists by (updated_at, id), so the new circle comes back last.
  listCirclesMock.mockResolvedValueOnce(
    circlesResponse({
      circles: [
        circle({ id: 'a', name: 'a' }),
        circle({ id: 'c', name: 'c' }),
        circle({ id: 'b', name: 'b' }),
      ],
      members: [],
    }),
  );

  renderPage();
  await screen.findByText('c');
  fireEvent.change(screen.getByPlaceholderText('New circle name…'), { target: { value: 'b' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));
  await screen.findByText('Circle created');

  const names = screen
    .getAllByRole('listitem')
    .map((li) => li.querySelector('.MuiListItemText-primary')?.textContent);
  expect(names).toEqual(['a', 'b', 'c']);
});

test('renaming a circle calls updateCircle with the id and new name', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  updateCircleMock.mockResolvedValue(circle({ name: 'Renamed Club' }));

  renderPage();
  await screen.findByText('Book Club');

  fireEvent.click(screen.getByLabelText(/^Edit\b/));
  const editInput = screen.getByDisplayValue('Book Club');
  fireEvent.change(editInput, { target: { value: 'Renamed Club' } });
  fireEvent.click(screen.getByLabelText('Save'));

  await waitFor(() => expect(updateCircleMock).toHaveBeenCalledWith('c1', 'Renamed Club'));
  expect(await screen.findByText('Circle renamed')).toBeInTheDocument();
});

test('canceling a rename discards the edit without calling updateCircle', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());

  renderPage();
  await screen.findByText('Book Club');

  fireEvent.click(screen.getByLabelText(/^Edit\b/));
  fireEvent.change(screen.getByDisplayValue('Book Club'), { target: { value: 'Discarded' } });
  fireEvent.click(screen.getByLabelText('Cancel'));

  expect(updateCircleMock).not.toHaveBeenCalled();
  expect(await screen.findByText('Book Club')).toBeInTheDocument();
});

test('deleting a circle prompts for confirmation naming the circle and calls deleteCircle', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  listCirclesMock.mockResolvedValue(circlesResponse());
  deleteCircleMock.mockResolvedValue(undefined);

  renderPage();
  await screen.findByText('Book Club');

  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      'Delete the circle "Book Club"? It will be removed from every contact that has it.',
    ),
  );
  await waitFor(() => expect(deleteCircleMock).toHaveBeenCalledWith('c1'));
  expect(await screen.findByText('Circle deleted')).toBeInTheDocument();

  confirmSpy.mockRestore();
});

test('declining the delete confirmation never calls deleteCircle', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());

  renderPage();
  await screen.findByText('Book Club');

  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  expect(deleteCircleMock).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

test('deleting a circle that is in the CardDAV sync scope adds the pre-flight warning', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockResolvedValue({
    mode: 'include',
    circle_ids: ['c1'],
    default_circle_id: 'c1',
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 1,
    total_count: 1,
    warnings: [],
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      'Delete the circle "Book Club"? It will be removed from every contact that has it. This circle is your default circle for phone-created contacts; the default will be cleared.',
    ),
  );
  expect(deleteCircleMock).not.toHaveBeenCalled();
  confirmSpy.mockRestore();
});

const baseDeleteConfirm =
  'Delete the circle "Book Club"? It will be removed from every contact that has it.';

test('deleting a non-default circle included in the sync scope warns its contacts will leave', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockResolvedValue({
    mode: 'include',
    circle_ids: ['c1'],
    default_circle_id: 'other',
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 1,
    total_count: 1,
    warnings: [],
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      `${baseDeleteConfirm} This circle is in your CardDAV sync scope; deleting it will remove its contacts from your devices.`,
    ),
  );
  confirmSpy.mockRestore();
});

test('deleting a circle outside an include scope uses the plain confirmation', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockResolvedValue({
    mode: 'include',
    circle_ids: [],
    default_circle_id: null,
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 0,
    total_count: 1,
    warnings: [],
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith(baseDeleteConfirm));
  confirmSpy.mockRestore();
});

test('deleting a circle excluded from the sync scope warns its contacts will start syncing', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockResolvedValue({
    mode: 'exclude',
    circle_ids: ['c1'],
    default_circle_id: null,
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 0,
    total_count: 1,
    warnings: [],
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      `${baseDeleteConfirm} This circle is excluded from your CardDAV sync scope; deleting it will start syncing its contacts to your devices.`,
    ),
  );
  confirmSpy.mockRestore();
});

test('deleting a circle not excluded from an exclude scope uses the plain confirmation', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockResolvedValue({
    mode: 'exclude',
    circle_ids: [],
    default_circle_id: null,
    updated_at: '2026-01-01T00:00:00Z',
    in_scope_count: 1,
    total_count: 1,
    warnings: [],
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith(baseDeleteConfirm));
  confirmSpy.mockRestore();
});

test('a failed sync-scope read falls back to the plain confirmation', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false);
  listCirclesMock.mockResolvedValue(circlesResponse());
  getScopeMock.mockRejectedValue(new UserFacingError('carddav unavailable'));

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() => expect(confirmSpy).toHaveBeenCalledWith(baseDeleteConfirm));
  confirmSpy.mockRestore();
});

test('creating a tag calls createTag with the trimmed name, refreshes, and shows success', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockResolvedValueOnce(tagsResponse({ tags: [], contacts: [] }));
  createTagMock.mockResolvedValue({ message: 'ok', tag: tag({ id: 't2', name: 'New Tag' }) });
  listTagsMock.mockResolvedValueOnce(tagsResponse({ tags: [tag({ id: 't2', name: 'New Tag' })] }));

  renderPage(['/circles?tab=tags']);
  await screen.findByText(
    "No tags yet. Tags are free-form labels for cross-cutting topics — add one below, or from a contact's page.",
  );

  fireEvent.change(screen.getByPlaceholderText('New tag name…'), { target: { value: 'New Tag' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add' }));

  await waitFor(() => expect(createTagMock).toHaveBeenCalledWith('New Tag'));
  expect(await screen.findByText('Tag created')).toBeInTheDocument();
});

test('the tag Add button is disabled for a blank/whitespace-only name', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockResolvedValue(tagsResponse({ tags: [], contacts: [] }));

  renderPage(['/circles?tab=tags']);
  await screen.findByText(
    "No tags yet. Tags are free-form labels for cross-cutting topics — add one below, or from a contact's page.",
  );

  const addButton = screen.getByRole('button', { name: 'Add' });
  expect(addButton).toBeDisabled();

  fireEvent.change(screen.getByPlaceholderText('New tag name…'), { target: { value: '   ' } });
  expect(addButton).toBeDisabled();
  expect(createTagMock).not.toHaveBeenCalled();
});

test('renaming a tag calls updateTag with the id and new name', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockResolvedValue(tagsResponse());
  updateTagMock.mockResolvedValue(tag({ name: 'Renamed Tag' }));

  renderPage(['/circles?tab=tags']);
  await screen.findByText('VIP');

  fireEvent.click(screen.getByLabelText(/^Edit\b/));
  fireEvent.change(screen.getByDisplayValue('VIP'), { target: { value: 'Renamed Tag' } });
  fireEvent.click(screen.getByLabelText('Save'));

  await waitFor(() => expect(updateTagMock).toHaveBeenCalledWith('t1', 'Renamed Tag'));
  expect(await screen.findByText('Tag renamed')).toBeInTheDocument();
});

test('deleting a tag prompts for confirmation naming the tag and calls deleteTag', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  listCirclesMock.mockResolvedValue(circlesResponse({ circles: [], members: [] }));
  listTagsMock.mockResolvedValue(tagsResponse());
  deleteTagMock.mockResolvedValue(undefined);

  renderPage(['/circles?tab=tags']);
  await screen.findByText('VIP');

  fireEvent.click(screen.getByLabelText(/^Delete\b/));

  await waitFor(() =>
    expect(confirmSpy).toHaveBeenCalledWith(
      'Delete the tag "VIP"? It will be removed from every contact that has it.',
    ),
  );
  await waitFor(() => expect(deleteTagMock).toHaveBeenCalledWith('t1'));
  expect(await screen.findByText('Tag deleted')).toBeInTheDocument();

  confirmSpy.mockRestore();
});

test('shows a circle description and colour dot in the list', async () => {
  listCirclesMock.mockResolvedValue(
    circlesResponse({ circles: [circle({ description: 'Meets monthly', color: 'teal' })] }),
  );

  renderPage();

  expect(await screen.findByText(/Meets monthly/)).toBeInTheDocument();
  expect(screen.getByTestId('circle-color-dot')).toBeInTheDocument();
});

test('circle detail shows member count and an empty timeline state', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  vi.mocked(getCircleTimeline).mockResolvedValue({
    items: [],
    next_cursor: '',
    limit: 25,
    member_count: 1,
  });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByRole('button', { name: /^Details for\b/ }));

  expect(await screen.findByText(/No notes or activities for this circle/)).toBeInTheDocument();
  expect(getCircleTimeline).toHaveBeenCalledWith('c1', { cursor: undefined });
});

test('circle detail lists member timeline items and saves description and colour', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  vi.mocked(getCircleTimeline).mockResolvedValue({
    items: [
      { type: 'note', id: '1', date: '2026-02-01T00:00:00Z', data: { content: 'Met for coffee' } },
    ] as never,
    next_cursor: '',
    limit: 25,
    member_count: 1,
  });
  updateCircleMock.mockResolvedValue(circle());

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByRole('button', { name: /^Details for\b/ }));

  expect(await screen.findByText('Met for coffee')).toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('Description'), { target: { value: '  Monthly  ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Blue' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() =>
    expect(updateCircleMock).toHaveBeenCalledWith('c1', 'Book Club', {
      description: 'Monthly',
      color: 'blue',
    }),
  );
});

test('circle detail surfaces a timeline load error and can load more', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  vi.mocked(getCircleTimeline)
    .mockResolvedValueOnce({
      items: [
        { type: 'activity', id: '1', date: '2026-02-01T00:00:00Z', data: { title: 'Hike' } },
      ] as never,
      next_cursor: 'NEXT',
      limit: 25,
      member_count: 1,
    })
    .mockResolvedValueOnce({
      items: [
        { type: 'note', id: '2', date: '2026-01-01T00:00:00Z', data: { content: 'Older' } },
      ] as never,
      next_cursor: '',
      limit: 25,
      member_count: 1,
    });

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByRole('button', { name: /^Details for\b/ }));
  expect(await screen.findByText('Hike')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Load more' }));
  expect(await screen.findByText('Older')).toBeInTheDocument();
  expect(screen.getByText('Hike')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  await waitFor(() => expect(screen.queryByText('Older')).not.toBeInTheDocument());
});

test('circle detail shows an error when the timeline fails to load', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  vi.mocked(getCircleTimeline).mockRejectedValue(new UserFacingError('timeline down'));
  silenceAppConsoleErrors();

  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByRole('button', { name: /^Details for\b/ }));

  expect(await screen.findByRole('alert')).toBeInTheDocument();
});

// Standing shares (ADR 0042, #2292): circles (not tags) can be shared; the grant
// names the circle's id.
test('a circle offers a standing share; tags do not', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  const posts: unknown[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (url.includes('/share-grants') && init?.method === 'POST') {
        posts.push(JSON.parse(init.body as string));
        return { ok: true, json: async () => ({ share_grant: { id: 'g1', to_username: 'bob' } }) };
      }
      if (url.includes('/users/directory'))
        return { ok: true, json: async () => ({ users: [{ id: 2, username: 'bob' }] }) };
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  renderPage();
  await screen.findByText('Book Club');
  fireEvent.click(screen.getByRole('button', { name: 'Share circle Book Club' }));
  expect(await screen.findByRole('dialog', { name: 'Share this circle' })).toBeInTheDocument();
  const input = await screen.findByRole('combobox', { name: 'Recipient' });
  fireEvent.keyDown(input, { key: 'ArrowDown' });
  fireEvent.click(await screen.findByRole('option', { name: 'bob' }));
  fireEvent.click(screen.getByRole('button', { name: 'Share' }));
  await waitFor(() => expect(posts).toHaveLength(1));
  expect(posts[0]).toEqual({ to_user_id: 2, entity_type: 'circle', entity_id: 'c1' });
  vi.unstubAllGlobals();
});

test('the tags tab has no share action', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  listTagsMock.mockResolvedValue(tagsResponse());
  renderPage(['/circles?tab=tags']);
  await screen.findByText('VIP');
  expect(screen.queryByRole('button', { name: /^Share circle/ })).not.toBeInTheDocument();
});

// #3845: Circles, Tags and Households share one Groups switcher. The old
// Circles/Tags tab strip is replaced by the router-link switcher, while ?tab=
// stays the source of truth for the active tab (deep links keep working).
test('the page-header group switcher links Circles, Tags and Households with Circles current', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  renderPage();
  await screen.findByText('Book Club');

  const header = screen.getByTestId('page-header');
  const group = within(header).getByRole('group', { name: 'Group views' });
  const circles = within(group).getByRole('link', { name: 'Circles' });
  const tags = within(group).getByRole('link', { name: 'Tags' });
  const households = within(group).getByRole('link', { name: 'Households' });
  expect(circles).toHaveAttribute('href', '/circles');
  expect(circles).toHaveAttribute('aria-current', 'page');
  expect(tags).toHaveAttribute('href', '/circles?tab=tags');
  expect(tags).not.toHaveAttribute('aria-current');
  expect(households).toHaveAttribute('href', '/households');
  expect(households).not.toHaveAttribute('aria-current');
  for (const link of [circles, tags, households]) {
    expect(link).not.toHaveAttribute('aria-pressed');
  }
  expect(screen.getByRole('heading', { level: 1, name: 'Circles & Tags' })).toBeInTheDocument();
  expect(screen.queryByRole('tablist')).not.toBeInTheDocument();

  await expectNoA11yViolations();
});

test('on the Tags tab the switcher marks Tags current and still links Circles', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  listTagsMock.mockResolvedValue(tagsResponse());
  renderPage(['/circles?tab=tags']);
  await screen.findByText('VIP');

  const group = screen.getByRole('group', { name: 'Group views' });
  const circles = within(group).getByRole('link', { name: 'Circles' });
  const tags = within(group).getByRole('link', { name: 'Tags' });
  const households = within(group).getByRole('link', { name: 'Households' });
  expect(circles).toHaveAttribute('href', '/circles');
  expect(circles).not.toHaveAttribute('aria-current');
  expect(tags).toHaveAttribute('href', '/circles?tab=tags');
  expect(tags).toHaveAttribute('aria-current', 'page');
  expect(households).toHaveAttribute('href', '/households');
  expect(households).not.toHaveAttribute('aria-current');

  fireEvent.click(circles);
  await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/circles$/));
  expect(await screen.findByText('Book Club')).toBeInTheDocument();
});

test('choosing Households from Circles navigates to /households', async () => {
  listCirclesMock.mockResolvedValue(circlesResponse());
  renderPage();
  await screen.findByText('Book Club');

  fireEvent.click(screen.getByRole('link', { name: 'Households' }));
  await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/households'));
});
