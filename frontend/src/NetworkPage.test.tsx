import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { expectNoA11yViolations } from './testSupport/axe';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import './i18n/config';
import type { Activity } from './api/activities';
import { ApiError } from './api/client';
import { DateFormatProvider } from './DateFormatProvider';
import NetworkPage from './NetworkPage';
import type { GraphData, GraphNode } from './types/graph';
import { computeFilteredGraphData } from './utils/networkGraphData';

// NetworkGraph renders to a canvas via react-force-graph-2d, which is out of
// scope here (triaged as low-value) and not meaningfully testable under
// jsdom. Replace it with a stub that exposes the callback props NetworkPage
// wires up, so this file can exercise NetworkPage's own handlers without
// touching canvas rendering.
vi.mock('./components/NetworkGraph', () => ({
  default: (props: {
    data: GraphData;
    onNodeClick: (node: GraphNode) => void;
    onActivityClick?: (node: GraphNode) => void;
    selectedCircle?: string;
    showRelationships: boolean;
    showActivities: boolean;
    showCircles: boolean;
    centeredNodeId?: string;
    circleNamesByUid?: Map<string, string[]>;
  }) => {
    const filtered = computeFilteredGraphData(props.data, {
      selectedCircle: props.selectedCircle,
      showRelationships: props.showRelationships,
      showActivities: props.showActivities,
      showCircles: props.showCircles,
      centeredNodeId: props.centeredNodeId,
      circleNamesByUid: props.circleNamesByUid,
    });
    return (
      <div data-testid="network-graph-stub">
        <div data-testid="selected-circle">{props.selectedCircle ?? ''}</div>
        <div data-testid="graph-filtered-node-ids">
          {filtered.nodes.map((node) => node.id).join(',')}
        </div>
        <button
          type="button"
          onClick={() => props.onNodeClick({ id: 'c-1', type: 'contact', label: 'Alice' })}
        >
          trigger-node-click
        </button>
        <button
          type="button"
          onClick={() =>
            props.onActivityClick?.({ id: 'a-7', type: 'activity', label: 'Coffee Chat' })
          }
        >
          trigger-activity-click
        </button>
      </div>
    );
  },
}));

const mockUseGraphResult = {
  data: {
    nodes: [
      { id: 'c-1', type: 'contact', label: 'Alice' },
      { id: 'a-7', type: 'activity', label: 'Coffee Chat' },
    ],
    edges: [],
  } as GraphData,
  loading: false,
  error: null as string | null,
  refetch: vi.fn(),
};

const useGraphCalls: boolean[] = [];
const useGraphEntityCalls: boolean[] = [];

vi.mock('./hooks/useGraph', () => ({
  useGraph: (full = false, includeEntities = false) => {
    useGraphCalls.push(full);
    useGraphEntityCalls.push(includeEntities);
    return mockUseGraphResult;
  },
}));

const mockUseCirclesResult = {
  circles: [
    { id: 'circle-1', name: 'Family', created_at: '', updated_at: '' },
    { id: 'circle-2', name: 'Work', created_at: '', updated_at: '' },
  ],
  circleNamesByUid: new Map<string, string[]>(),
  loading: false,
};

vi.mock('./hooks/useCircles', () => ({
  useCircles: () => mockUseCirclesResult,
}));

const mockActivity: Activity = {
  ID: 7,
  revision: 4,
  title: 'Coffee Chat',
  description: 'Catch up',
  location: 'Cafe',
  date: '2026-03-01T00:00:00Z',
  CreatedAt: '2026-01-01T00:00:00Z',
  UpdatedAt: '2026-01-01T00:00:00Z',
  contacts: [],
};

const getActivity = vi.fn();
const updateActivity = vi.fn();
const deleteActivity = vi.fn();

vi.mock('./api/activities', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/activities')>();
  return {
    ...actual,
    getActivity: (...args: unknown[]) => getActivity(...args),
    updateActivity: (...args: unknown[]) => updateActivity(...args),
    deleteActivity: (...args: unknown[]) => deleteActivity(...args),
  };
});

const getAllContacts = vi.fn();

vi.mock('./api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contacts')>();
  return {
    ...actual,
    getAllContacts: (...args: unknown[]) => getAllContacts(...args),
  };
});

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
  getActivity.mockReset().mockResolvedValue(mockActivity);
  updateActivity.mockReset().mockResolvedValue({ ...mockActivity });
  deleteActivity.mockReset().mockResolvedValue(undefined);
  getAllContacts.mockReset().mockResolvedValue([]);
  mockUseGraphResult.error = null;
  mockUseGraphResult.data = { ...mockUseGraphResult.data, scoped: undefined, depth: undefined };
  mockUseGraphResult.loading = false;
  mockUseGraphResult.refetch.mockReset();
  mockUseCirclesResult.loading = false;
  mockUseCirclesResult.circleNamesByUid = new Map<string, string[]>();
  useGraphCalls.length = 0;
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.clearAllMocks();
});

async function renderPage() {
  const { default: NetworkPage } = await import('./NetworkPage');
  return render(
    <DateFormatProvider>
      <MemoryRouter>
        <NetworkPage />
      </MemoryRouter>
    </DateFormatProvider>,
  );
}

test('handleActivityNodeClick fetches the activity and opens the edit dialog', async () => {
  await renderPage();

  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));

  await waitFor(() => {
    expect(getActivity).toHaveBeenCalledWith(7);
  });
  expect(getAllContacts).toHaveBeenCalledWith({ limit: 1000 });

  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });
});

test('handleActivityNodeClick logs and does not open the dialog when the fetch fails', async () => {
  const consoleError = silenceAppConsoleErrors();
  getActivity.mockRejectedValueOnce(new Error('not found'));

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));

  await waitFor(() => {
    expect(consoleError).toHaveBeenCalledWith('Failed to fetch activity:', expect.any(Error));
  });
  expect(screen.queryByDisplayValue('Coffee Chat')).toBeNull();
  consoleError.mockRestore();
});

test('handleActivitySave submits the edited fields and closes the dialog', async () => {
  await renderPage();

  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(updateActivity).toHaveBeenCalledWith(
      7,
      expect.objectContaining({
        title: 'Coffee Chat',
        description: 'Catch up',
        location: 'Cafe',
        contact_ids: [],
      }),
      4,
    );
  });

  await waitFor(() => {
    expect(screen.queryByDisplayValue('Coffee Chat')).toBeNull();
  });
  await waitFor(() => {
    expect(mockUseGraphResult.refetch).toHaveBeenCalledTimes(1);
  });
});

test('handleActivitySave does nothing when the title has been cleared', async () => {
  await renderPage();

  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });

  const titleInput = screen.getByDisplayValue('Coffee Chat');
  fireEvent.change(titleInput, { target: { value: '   ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  // Guard clause returns before calling updateActivity, and the dialog stays open.
  expect(updateActivity).not.toHaveBeenCalled();
  expect(screen.getByRole('button', { name: 'Save' })).toBeDefined();
});

test('handleActivitySave logs on a failed update and leaves the dialog open', async () => {
  const consoleError = silenceAppConsoleErrors();
  updateActivity.mockRejectedValueOnce(new Error('server down'));

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(consoleError).toHaveBeenCalledWith('Failed to update activity:', expect.any(Error));
  });
  expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  expect(mockUseGraphResult.refetch).not.toHaveBeenCalled();
  consoleError.mockRestore();
});

test('a 412 on activity save opens the conflict dialog; Load latest closes the edit', async () => {
  updateActivity.mockRejectedValueOnce(new ApiError('stale', 'PRECONDITION_FAILED', 412));

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  const reload = await screen.findByRole('button', { name: 'Load latest version' });
  // Issue #4148: a 412 means the activity changed elsewhere, so the graph
  // reloads while the conflict dialog is shown.
  await waitFor(() => {
    expect(mockUseGraphResult.refetch).toHaveBeenCalledTimes(1);
  });

  // Keep editing: dialog closes, the edit stays open.
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  await waitFor(() => {
    expect(screen.queryByRole('button', { name: 'Load latest version' })).toBeNull();
  });
  expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();

  // Retry -> conflict again -> Load latest discards the edit.
  updateActivity.mockRejectedValueOnce(new ApiError('stale', 'PRECONDITION_FAILED', 412));
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Load latest version' }));
  await waitFor(() => {
    expect(screen.queryByDisplayValue('Coffee Chat')).toBeNull();
  });
  expect(reload).toBeDefined();
});

test('a 412 on activity delete opens the conflict dialog and keeps the edit open', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  deleteActivity.mockRejectedValueOnce(new ApiError('stale', 'PRECONDITION_FAILED', 412));

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await screen.findByRole('button', { name: 'Load latest version' });
  expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  await waitFor(() => {
    expect(mockUseGraphResult.refetch).toHaveBeenCalledTimes(1);
  });
});

test('saving an activity keeps its attendees as contact_ids', async () => {
  getActivity.mockResolvedValue({
    ...mockActivity,
    contacts: [{ ID: 3, firstname: 'Bo', lastname: 'Li' }],
  });

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(updateActivity).toHaveBeenCalledWith(
      7,
      expect.objectContaining({ contact_ids: [3] }),
      4,
    );
  });
});

test('a non-412 failure on activity delete logs and leaves the dialog open', async () => {
  const consoleError = silenceAppConsoleErrors();
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  deleteActivity.mockRejectedValueOnce(new Error('server down'));

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });
  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() => {
    expect(consoleError).toHaveBeenCalledWith('Failed to delete activity:', expect.any(Error));
  });
  expect(screen.queryByRole('button', { name: 'Load latest version' })).toBeNull();
  expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  expect(mockUseGraphResult.refetch).not.toHaveBeenCalled();
  consoleError.mockRestore();
});

test('saving an activity with no description, location, date or contacts sends the blank fallbacks', async () => {
  getActivity.mockResolvedValue({
    ...mockActivity,
    description: '',
    location: '',
    date: '',
    contacts: undefined,
  });

  await renderPage();
  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });
  fireEvent.click(screen.getByRole('button', { name: 'Save' }));

  await waitFor(() => {
    expect(updateActivity).toHaveBeenCalledWith(
      7,
      expect.objectContaining({
        description: '',
        location: '',
        date: expect.any(String),
        contact_ids: [],
      }),
      4,
    );
  });
});

test('deleting the activity confirms, calls deleteActivity, and closes the dialog', async () => {
  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);
  await renderPage();

  fireEvent.click(screen.getByRole('button', { name: 'trigger-activity-click' }));
  await waitFor(() => {
    expect(screen.getByDisplayValue('Coffee Chat')).toBeDefined();
  });

  fireEvent.click(screen.getByRole('button', { name: /^Delete\b/ }));

  await waitFor(() => {
    expect(deleteActivity).toHaveBeenCalledWith(7, 4);
  });
  await waitFor(() => {
    expect(screen.queryByDisplayValue('Coffee Chat')).toBeNull();
  });
  await waitFor(() => {
    expect(mockUseGraphResult.refetch).toHaveBeenCalledTimes(1);
  });
  confirmSpy.mockRestore();
});

test('handleCircleChange updates the selected circle passed down to the graph', async () => {
  await renderPage();

  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(screen.getByRole('option', { name: 'Family' }));

  await waitFor(() => {
    expect(screen.getByTestId('selected-circle').textContent).toBe('Family');
  });
});

// Issue #4142: real circle memberships are keyed by contact VCardUID while
// graph contact nodes carry numeric c-<id> ids, so the page must join through
// node.uid.
test('production-shaped circle filter keeps matching contacts and synthesizes the circle node', async () => {
  mockUseGraphResult.data = {
    nodes: [
      { id: 'c-1', type: 'contact', label: 'Alice', uid: 'uid-1' },
      { id: 'c-2', type: 'contact', label: 'Bob', uid: 'uid-2' },
      { id: 'c-3', type: 'contact', label: 'Carol', uid: 'uid-3' },
    ],
    edges: [],
  };
  mockUseCirclesResult.circleNamesByUid = new Map<string, string[]>([
    ['uid-1', ['Family']],
    ['uid-2', ['Family']],
    ['uid-3', ['Work']],
  ]);

  await renderPage();

  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(screen.getByRole('option', { name: 'Family' }));

  await waitFor(() => {
    expect(screen.getByTestId('graph-filtered-node-ids').textContent).toBe('c-1,c-2');
  });
  expect(screen.getByRole('button', { name: 'Alice' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Bob' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Carol' })).toBeNull();

  fireEvent.click(screen.getByLabelText('Circles'));

  await waitFor(() => {
    expect(screen.getByTestId('graph-filtered-node-ids').textContent).toContain('circle-Family');
  });
});

test('filter toggles read their initial state from localStorage', async () => {
  localStorage.setItem('network-show-relationships', 'false');
  localStorage.setItem('network-show-activities', 'false');
  localStorage.setItem('network-show-circles', 'true');

  await renderPage();

  expect((screen.getByLabelText('Relationships') as HTMLInputElement).checked).toBe(false);
  expect((screen.getByLabelText('Activities') as HTMLInputElement).checked).toBe(false);
  expect((screen.getByLabelText('Circles') as HTMLInputElement).checked).toBe(true);
});

test('toggling a filter switch persists the new value to localStorage', async () => {
  await renderPage();

  // Defaults: relationships/activities on, circles off.
  expect(localStorage.getItem('network-show-circles')).toBe('false');

  fireEvent.click(screen.getByLabelText('Circles'));

  await waitFor(() => {
    expect(localStorage.getItem('network-show-circles')).toBe('true');
  });

  fireEvent.click(screen.getByLabelText('Relationships'));
  await waitFor(() => {
    expect(localStorage.getItem('network-show-relationships')).toBe('false');
  });
});

test('the selected circle is restored from localStorage on load', async () => {
  localStorage.setItem('network-selected-circle', 'Work');

  await renderPage();

  await waitFor(() => {
    expect(screen.getByTestId('selected-circle').textContent).toBe('Work');
  });
});

test('choosing a circle persists it to localStorage', async () => {
  await renderPage();

  fireEvent.mouseDown(screen.getByLabelText('Filter by Circle'));
  fireEvent.click(screen.getByRole('option', { name: 'Family' }));

  await waitFor(() => {
    expect(localStorage.getItem('network-selected-circle')).toBe('Family');
  });
});

test('a persisted circle that no longer exists is dropped once circles finish loading, not before', async () => {
  localStorage.setItem('network-selected-circle', 'Deleted Circle');
  mockUseCirclesResult.loading = true;

  const { default: NetworkPage } = await import('./NetworkPage');
  const { rerender } = render(
    <DateFormatProvider>
      <MemoryRouter>
        <NetworkPage />
      </MemoryRouter>
    </DateFormatProvider>,
  );

  // Still loading circles -- the stale value must not be wiped out yet.
  expect(screen.getByTestId('selected-circle').textContent).toBe('Deleted Circle');
  expect(localStorage.getItem('network-selected-circle')).toBe('Deleted Circle');

  mockUseCirclesResult.loading = false;
  rerender(
    <DateFormatProvider>
      <MemoryRouter>
        <NetworkPage />
      </MemoryRouter>
    </DateFormatProvider>,
  );

  await waitFor(() => {
    expect(screen.getByTestId('selected-circle').textContent).toBe('');
  });
  expect(localStorage.getItem('network-selected-circle')).toBe('');
});

test('a persisted circle that still exists survives once circles finish loading', async () => {
  localStorage.setItem('network-selected-circle', 'Family');
  mockUseCirclesResult.loading = false;

  await renderPage();

  await waitFor(() => {
    expect(screen.getByTestId('selected-circle').textContent).toBe('Family');
  });
  expect(localStorage.getItem('network-selected-circle')).toBe('Family');
});

// Issue #1791: GET /graph defaults to the ego-network of the self contact; the
// whole account is an explicit opt-in.
test('fetches the ego-network by default and explains the scope', async () => {
  mockUseGraphResult.data = { ...mockUseGraphResult.data, scoped: true, depth: 2 };
  await renderPage();

  expect(useGraphCalls.every((full) => full === false)).toBe(true);
  expect(
    screen.getByText(/Showing your own contact and everyone within 2 connections of it/),
  ).toBeInTheDocument();
});

test('the "Show entire network" switch asks for the full graph and hides the ego notice', async () => {
  mockUseGraphResult.data = { ...mockUseGraphResult.data, scoped: true, depth: 2 };
  await renderPage();

  fireEvent.click(screen.getByRole('switch', { name: 'Show entire network' }));

  await waitFor(() => expect(useGraphCalls.at(-1)).toBe(true));
  expect(screen.queryByText(/Showing your own contact/)).not.toBeInTheDocument();
});

test('an unscoped graph shows no ego notice', async () => {
  await renderPage();
  expect(screen.queryByText(/Showing your own contact/)).not.toBeInTheDocument();
});

test('a refetch error keeps the page and its controls visible', async () => {
  mockUseGraphResult.error = 'boom';
  await renderPage();

  expect(screen.getByText('boom')).toBeInTheDocument();
  expect(screen.getByRole('switch', { name: 'Show entire network' })).toBeInTheDocument();
});

// Issue #2301 / ADR 0043 decision 2: entity nodes are an explicit opt-in.
test('the entities toggle starts off and turns on include_entities', async () => {
  useGraphEntityCalls.length = 0;
  await renderPage();
  const toggle = screen.getByRole('switch', { name: 'Organisations, places & pets' });
  expect(toggle).not.toBeChecked();
  expect(useGraphEntityCalls.every((v) => v === false)).toBe(true);
  fireEvent.click(toggle);
  expect(useGraphEntityCalls[useGraphEntityCalls.length - 1]).toBe(true);
});

// #3844: Network is one of the three Contacts views; the switcher lives in the
// page header and marks Network current.
function LocationProbe() {
  const location = useLocation();
  return <div data-testid="location">{location.pathname + location.search}</div>;
}

function renderNetworkAt(initialEntry = '/network') {
  return render(
    <DateFormatProvider>
      <MemoryRouter initialEntries={[initialEntry]}>
        <Routes>
          <Route path="/network" element={<NetworkPage />} />
          <Route path="*" element={<LocationProbe />} />
        </Routes>
      </MemoryRouter>
    </DateFormatProvider>,
  );
}

test('the page-header view switcher links List, Network and Map with Network current', async () => {
  renderNetworkAt();

  const header = screen.getByTestId('page-header');
  const group = within(header).getByRole('group', { name: 'People views' });
  const list = within(group).getByRole('link', { name: 'List' });
  const network = within(group).getByRole('link', { name: 'Network' });
  const map = within(group).getByRole('link', { name: 'Map' });
  expect(list).toHaveAttribute('href', '/contacts');
  expect(list).not.toHaveAttribute('aria-current');
  expect(network).toHaveAttribute('href', '/network');
  expect(network).toHaveAttribute('aria-current', 'page');
  expect(map).toHaveAttribute('href', '/map');
  expect(map).not.toHaveAttribute('aria-current');
  for (const link of [list, network, map]) expect(link).not.toHaveAttribute('aria-pressed');

  await expectNoA11yViolations();
});

test('choosing List and Map from Network navigates to their routes', async () => {
  renderNetworkAt();
  fireEvent.click(screen.getByRole('link', { name: 'List' }));
  await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/contacts'));

  cleanup();
  renderNetworkAt();
  fireEvent.click(screen.getByRole('link', { name: 'Map' }));
  await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent('/map'));
});
