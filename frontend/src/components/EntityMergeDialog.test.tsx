import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import '../i18n/config';
import { ApiError } from '../api/client';
import {
  type Entity,
  type EntityMergeResponse,
  getEntity,
  listEntities,
  mergeEntity,
} from '../api/entities';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import EntityMergeDialog from './EntityMergeDialog';

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
});

vi.mock('../api/entities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/entities')>();
  return { ...actual, getEntity: vi.fn(), listEntities: vi.fn(), mergeEntity: vi.fn() };
});
const getMock = vi.mocked(getEntity);
const listMock = vi.mocked(listEntities);
const mergeMock = vi.mocked(mergeEntity);

function ent(id: string, name: string, core: Record<string, unknown> = {}): Entity {
  return {
    id,
    kind: 'organisation',
    name,
    core,
    sensitivity: 'normal',
    revision: 1,
    created_at: '',
    updated_at: '',
  };
}
const acme = ent('a', 'Acme', {});
const acmeInc = ent('b', 'Acme, Inc', { url: 'https://acme.test', notes: 'Big' });

function result(overrides: Partial<EntityMergeResponse> = {}): EntityMergeResponse {
  return {
    survivor: acme,
    loser_id: 'b',
    links_repointed: 3,
    links_collapsed: 0,
    primaries_demoted: [],
    field_values_moved: 0,
    field_values_dropped: [],
    resolved_fields: [],
    restore_scope: 'entity_only',
    ...overrides,
  };
}

beforeEach(() => {
  getMock.mockImplementation(async (id) => (id === 'a' ? acme : acmeInc));
  mergeMock.mockResolvedValue(result());
  listMock.mockResolvedValue({ entities: [acme, acmeInc], limit: 25, next_cursor: '' });
});

test('merges the loser into the survivor with explicit field resolutions only', async () => {
  const onMerged = vi.fn();
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={onMerged} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  expect(
    await screen.findByText(/Acme, Inc will be deleted and its contacts move to Acme/),
  ).toBeInTheDocument();

  // Nothing is filled unless the user ticks it (ADR 0043: no silent union).
  const url = screen.getByRole('checkbox', { name: 'Website' });
  expect(url).not.toBeChecked();
  expect(screen.getByRole('checkbox', { name: 'Notes' })).toBeInTheDocument();
  fireEvent.click(url);
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));

  await waitFor(() => expect(onMerged).toHaveBeenCalled());
  expect(mergeMock).toHaveBeenCalledWith('b', { into: 'a', resolutions: { url: 'loser' } });
  expect(onMerged.mock.calls[0][0].survivor.name).toBe('Acme');
});

test('with nothing ticked the request carries no resolutions', async () => {
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={vi.fn()} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  await screen.findByText(/will be deleted/);
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
  await waitFor(() => expect(mergeMock).toHaveBeenCalled());
  expect(mergeMock).toHaveBeenCalledWith('b', { into: 'a' });
});

test('swap flips which entity is kept', async () => {
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={vi.fn()} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  await screen.findByText(/Acme, Inc will be deleted/);
  fireEvent.click(screen.getByRole('button', { name: 'Swap which one is kept' }));
  expect(
    await screen.findByText(/Acme will be deleted and its contacts move to Acme, Inc/),
  ).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
  await waitFor(() => expect(mergeMock).toHaveBeenCalledWith('a', { into: 'b' }));
});

test('opened from an entity page, the user picks the survivor from same-kind entities', async () => {
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" onClose={vi.fn()} onMerged={vi.fn()} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  const mergeButton = await screen.findByRole('button', { name: 'Merge' });
  expect(mergeButton).toBeDisabled();

  fireEvent.mouseDown(screen.getByLabelText('Merge into'));
  const list = await screen.findByRole('listbox');
  // The entity being merged is never offered as its own survivor.
  expect(within(list).queryByText('Acme, Inc')).not.toBeInTheDocument();
  fireEvent.click(within(list).getByText('Acme'));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Merge' })).toBeEnabled());
  expect(listMock).toHaveBeenCalledWith(expect.objectContaining({ kind: 'organisation' }));
});

test('a merge error is shown and onMerged is not called', async () => {
  mergeMock.mockRejectedValueOnce(
    new ApiError('Only entities of the same kind can be merged', 'VALIDATION_ERROR', 422),
  );
  const onMerged = vi.fn();
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={onMerged} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  await screen.findByText(/will be deleted/);
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('same kind');
  expect(onMerged).not.toHaveBeenCalled();
});

test('the merge outcome is reported: links moved and any primary that had to be demoted', async () => {
  mergeMock.mockResolvedValue(
    result({ links_repointed: 3, primaries_demoted: [{ link_id: 'l', contact_vcard_uid: 'u' }] }),
  );
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={vi.fn()} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  await screen.findByText(/will be deleted/);
  fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
  expect(
    await screen.findByText(
      'Merged into Acme. 3 links moved. 1 contact had two primaries; the existing one was kept.',
    ),
  ).toBeInTheDocument();
});

// #2701/#2743: with identical names the intro must say which one survives, using the
// distinct-contact counts the list/suggestions supply -- never the detail endpoint's
// link-row count (decoy 99 below), so the two definitions are not mixed in one view.
const mkSame = (id: string, updated: string): Entity => ({
  ...ent(id, 'Green Acres Co-op'),
  updated_at: updated,
  link_count: 99,
});

test('with the same name on both sides the intro adds updated date and the supplied contact counts (#2743)', async () => {
  getMock.mockImplementation(async (id) =>
    id === 'a' ? mkSame('a', '2026-03-05T10:00:00Z') : mkSame('b', '2026-04-19T10:00:00Z'),
  );
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog
          open
          loserId="b"
          survivorId="a"
          loserLinkCount={1}
          survivorLinkCount={2}
          onClose={vi.fn()}
          onMerged={vi.fn()}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  const intro = await screen.findByText(/will be deleted and its contacts move to/);
  expect(intro.textContent).toMatch(
    /^Green Acres Co-op \(updated .+, 1 contact\) will be deleted and its contacts move to Green Acres Co-op \(updated .+, 2 contacts\)\./,
  );
  expect(intro.textContent).not.toMatch(/99/);
});

test('without supplied counts the intro shows only the updated date, never the detail link-row count (#2743)', async () => {
  getMock.mockImplementation(async (id) =>
    id === 'a' ? mkSame('a', '2026-03-05T10:00:00Z') : mkSame('b', '2026-04-19T10:00:00Z'),
  );
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog open loserId="b" survivorId="a" onClose={vi.fn()} onMerged={vi.fn()} />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  const intro = await screen.findByText(/will be deleted and its contacts move to/);
  expect(intro.textContent).toMatch(/\(updated [^,)]+\) will be deleted/);
  expect(intro.textContent).not.toMatch(/99|contacts\)/);
});

test('a survivor picked from the list is described with the list link_count (#2743)', async () => {
  const sameA = { ...mkSame('a', '2026-03-05T10:00:00Z'), link_count: 5 };
  listMock.mockResolvedValue({ entities: [sameA], limit: 25, next_cursor: '' });
  getMock.mockImplementation(async (id) =>
    id === 'a' ? mkSame('a', '2026-03-05T10:00:00Z') : mkSame('b', '2026-04-19T10:00:00Z'),
  );
  render(
    <SnackbarProvider>
      <DateFormatProvider>
        <EntityMergeDialog
          open
          loserId="b"
          loserLinkCount={2}
          onClose={vi.fn()}
          onMerged={vi.fn()}
        />
      </DateFormatProvider>
    </SnackbarProvider>,
  );
  fireEvent.mouseDown(await screen.findByLabelText('Merge into'));
  fireEvent.click(within(await screen.findByRole('listbox')).getByText('Green Acres Co-op'));
  const intro = await screen.findByText(/will be deleted and its contacts move to/);
  expect(intro.textContent).toMatch(
    /\(updated .+, 2 contacts\) will be deleted.*\(updated .+, 5 contacts\)\./,
  );
});

// Issue #4531: the server returns at most 100 entities per page.
describe('picking the survivor from more than one page (#4531)', () => {
  // Newest first, as the server sends them: not in name order. The entity being
  // merged ('b') is on the second page.
  const firstPage = Array.from({ length: 100 }, (_, i) =>
    ent(`e${100 - i}`, `Org ${String(100 - i).padStart(3, '0')}`),
  );
  const farAway = ent('far', 'Faraway');

  function servePages(secondPage: () => Entity[]) {
    listMock.mockImplementation(async ({ cursor }) =>
      cursor
        ? { entities: secondPage(), limit: 100, next_cursor: '' }
        : { entities: firstPage, limit: 100, next_cursor: 'page-2' },
    );
  }

  async function renderPicker() {
    render(
      <SnackbarProvider>
        <DateFormatProvider>
          <EntityMergeDialog open loserId="b" onClose={vi.fn()} onMerged={vi.fn()} />
        </DateFormatProvider>
      </SnackbarProvider>,
    );
    await screen.findByLabelText('Merge into');
    await waitFor(() => expect(screen.queryByRole('progressbar')).toBeNull());
    fireEvent.mouseDown(screen.getByLabelText('Merge into'));
  }

  const offered = () => screen.queryAllByRole('option').map((option) => option.textContent);

  test('offers every entity of the kind in list order, except the one being merged', async () => {
    servePages(() => [acmeInc, farAway]);
    await renderPicker();

    expect(offered()).toEqual([...firstPage.map((e) => e.name), 'Faraway']);
    expect(listMock.mock.calls.map(([params]) => params)).toEqual([
      { kind: 'organisation', limit: 100 },
      { kind: 'organisation', limit: 100, cursor: 'page-2' },
    ]);
  });

  test('merges into an entity from the second page', async () => {
    servePages(() => [acmeInc, farAway]);
    await renderPicker();

    fireEvent.click(await screen.findByText('Faraway'));
    fireEvent.click(screen.getByRole('button', { name: 'Merge' }));
    await waitFor(() => expect(mergeMock).toHaveBeenCalledWith('b', { into: 'far' }));
  });

  test('shows the error and offers no partial list when the second page fails', async () => {
    servePages(() => {
      throw new ApiError('page two down', 'INTERNAL_ERROR', 500);
    });
    await renderPicker();

    expect(offered()).toEqual([]);
    expect(screen.getByRole('alert')).toHaveTextContent('page two down');
  });

  test('makes exactly one list request when everything fits on one page', async () => {
    listMock.mockResolvedValue({ entities: firstPage, limit: 100, next_cursor: '' });
    await renderPicker();

    expect(offered()).toHaveLength(100);
    expect(listMock).toHaveBeenCalledTimes(1);
  });
});
