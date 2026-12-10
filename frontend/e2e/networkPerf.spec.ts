import type { GraphResponse } from '../src/types/graph';
import { GRAPH_RENDER_NODE_CEILING } from '../src/utils/graphBudget';
import { expect, test } from './fixtures';

const GRAPH_ROUTE = '**/api/v1/graph*';

/**
 * Network-graph render ceiling (issue #556, recommended actions 2 + 3).
 *
 * The force-directed layout in NetworkGraph.tsx runs on the main thread until
 * it settles; past a measured node/edge ceiling it stops settling and hangs
 * the tab. The defined behaviour above that ceiling is *not* a hang: the
 * canvas is not mounted, a notice points at the filters and the list view,
 * and NetworkListView (always in the DOM) remains the full view.
 *
 * This is the light, per-PR half: it stubs GET /graph with a synthetic
 * over-ceiling payload and asserts the degradation. The nightly
 * @perf-heavy benchmark (networkGraphScale.spec.ts) is what measures where
 * the real cliff is and keeps the ceiling honest.
 */

// Imported rather than copied so the spec and the app cannot drift (issue #3468).
const NODE_CEILING = GRAPH_RENDER_NODE_CEILING;

// Same reasoning as networkGraphScale.spec.ts's DECISION_TIMEOUT: the
// over-ceiling stub renders the notice *and* the always-mounted list view (one
// ListItemButton per contact, ~2500 of them) plus a computeFilteredGraphData
// pass in a single synchronous React commit. Under load that can exceed the 5 s
// default assertion timeout on a shared CI runner, and the first post-goto
// assertion (the notice) flakes red — issue #1641. The decision itself is
// deterministic once the render lands, and this spec is explicitly a trend
// signal for wall-clock (docs/development/web-perf-budgets.md), so wait
// generously for it.
const DECISION_TIMEOUT = 30_000;

interface StubNode {
  id: string;
  type: 'contact';
  label: string;
}
interface StubEdge {
  id: string;
  source: string;
  target: string;
  type: 'relationship';
  label: string;
}

function buildGraph(contactCount: number) {
  const nodes: StubNode[] = [];
  const edges: StubEdge[] = [];
  for (let i = 0; i < contactCount; i++) {
    nodes.push({ id: `c-${i}`, type: 'contact', label: `Perf Contact ${i}` });
    if (i > 0) {
      edges.push({
        id: `e-${i}`,
        source: `c-${i - 1}`,
        target: `c-${i}`,
        type: 'relationship',
        label: 'friend_of',
      });
    }
  }
  // Ties the synthetic stub to the real wire contract: a changed required
  // GraphNode/GraphEdge field fails `tsc` here (issue #3468).
  return { nodes, edges } satisfies GraphResponse;
}

test.describe('Network graph render ceiling', { tag: '@perf' }, () => {
  test('degrades to a notice + list view when the graph exceeds the ceiling, and recovers under a filter', async ({
    page,
  }) => {
    const huge = buildGraph(NODE_CEILING + 500);
    const small = buildGraph(40);

    await page.route(GRAPH_ROUTE, (route) => route.fulfill({ json: huge }));

    await page.goto('/network');

    // Degradation is visible; the canvas is not mounted.
    const notice = page.getByTestId('graph-over-budget');
    await expect(notice).toBeVisible({ timeout: DECISION_TIMEOUT });
    await expect(notice).toContainText(String(NODE_CEILING + 499)); // edge count = nodes - 1
    await expect(page.locator('canvas')).toHaveCount(0, { timeout: DECISION_TIMEOUT });

    // The always-in-DOM list view still lists the contacts (NetworkListView
    // renders one ListItemButton per contact) -- first and last, so a
    // truncated render would fail.
    await expect(page.getByRole('heading', { name: /network list view/i })).toBeVisible({
      timeout: DECISION_TIMEOUT,
    });
    await expect(page.getByRole('button', { name: 'Perf Contact 0', exact: true })).toBeVisible({
      timeout: DECISION_TIMEOUT,
    });
    await expect(
      page.getByRole('button', { name: `Perf Contact ${NODE_CEILING + 499}`, exact: true }),
    ).toBeVisible({ timeout: DECISION_TIMEOUT });

    // Serve a small payload (as a circle/contact filter would narrow it) and
    // confirm the canvas renders instead of the notice.
    await page.unroute(GRAPH_ROUTE);
    await page.route(GRAPH_ROUTE, (route) => route.fulfill({ json: small }));
    await page.reload();

    await expect(page.locator('canvas')).toHaveCount(1, { timeout: DECISION_TIMEOUT });
    await expect(page.getByTestId('graph-over-budget')).toHaveCount(0, {
      timeout: DECISION_TIMEOUT,
    });
  });
});
