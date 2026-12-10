import type { APIRequestContext, Locator } from '@playwright/test';
import {
  type CreatedContact,
  createTestContact,
  deleteTestContact,
  expect,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

/**
 * Issue #3520 (parent #3467): the network graph and the contact page's
 * Connections panel had backend/unit coverage but no Playwright journey
 * against the real bundle + backend. This spec seeds a sibling edge through
 * the API, then proves the same edge is rendered by both surfaces:
 *
 *   - Network page: the always-in-DOM list-view fallback shows the seeded
 *     contacts and their relationship descriptions, the contact filter narrows
 *     the graph to the ego-network, and the contact button navigates to the
 *     other person.
 *   - Contact detail: ConnectionsPanel lists the seeded connection with its
 *     display label and links to the other contact (and back again).
 *
 * The issue text says "open /network?from=<A uid>". NetworkPage does not read
 * a `from` URL parameter today (it persists a "Center on Contact" filter in
 * localStorage); the journey therefore uses the supported UI equivalent --
 * "Show entire network" + the Center on Contact filter -- rather than a URL
 * that the frontend would ignore. The API side of `?from=` is asserted
 * directly with GET /graph?from=<A uid> below.
 */

interface GraphNode {
  id: string;
  type: string;
  label: string;
}

interface GraphEdge {
  id: string;
  source: string;
  target: string;
  type: string;
  label: string;
}

interface GraphResponse {
  nodes: GraphNode[];
  edges: GraphEdge[];
  scoped?: boolean;
  from_vcard_uid?: string;
  depth?: number;
}

interface ConnectionsResponse {
  from_vcard_uid: string;
  from_name: string;
  depth: number;
  chains: Array<{
    target_id: number;
    target_vcard_uid: string;
    target_name: string;
    depth: number;
    steps: Array<{
      contact_id: number;
      contact_vcard_uid: string;
      contact_name: string;
      relation: string;
    }>;
  }>;
}

async function getJson<T>(request: APIRequestContext, path: string): Promise<T> {
  const response = await request.get(`${API_BASE_URL}${path}`);
  expect(response.ok(), `GET ${path} failed: ${response.status()} ${await response.text()}`).toBe(
    true,
  );
  return (await response.json()) as T;
}

async function seedSiblingEdge(
  request: APIRequestContext,
  source: CreatedContact,
  target: CreatedContact,
): Promise<{ id: string }> {
  const response = await request.post(`${API_BASE_URL}/relationship-edges`, {
    data: { source_id: source.uid, target_id: target.uid, type: 'sibling_of' },
  });
  expect(response.ok(), `seed sibling edge failed: ${await response.text()}`).toBe(true);
  const body = (await response.json()) as { relationship_edge: { id: string } };
  return body.relationship_edge;
}

/** The section whose h2 is "Connections" on the contact detail page. */
function connectionsCard(page: import('@playwright/test').Page) {
  return page
    .getByRole('heading', { name: 'Connections', exact: true })
    .locator(
      'xpath=ancestor::*[contains(concat(" ", normalize-space(@class), " "), " MuiCard-root ")]',
    );
}

/** The h2-labelled NetworkListView section, never the canvas. */
function networkListView(page: import('@playwright/test').Page) {
  return page.locator('section').filter({
    has: page.getByRole('heading', {
      name: 'Network list view',
      exact: true,
    }),
  });
}

/**
 * A contact's list-view row button. Its accessible name also carries the
 * health-band suffix ("Alice (Needs Attention)"), which depends on the score,
 * so match on the unique name rather than an exact string.
 */
function contactButton(list: Locator, name: string) {
  return list.getByRole('button').filter({ hasText: name });
}

/** The <li> that owns a contact's button (the description may name another contact). */
function contactRow(list: Locator, name: string) {
  return contactButton(list, name).locator('xpath=ancestor::li');
}

test.describe('Network graph journey', () => {
  test('renders a seeded sibling edge in the list fallback, filters to the ego-network, and navigates to the connection', async ({
    page,
  }) => {
    const suffix = Date.now().toString();
    const alice = await createTestContact(page.request, {
      firstname: `E2ENetworkAlice${suffix}`,
      lastname: 'Graph',
    });
    const bob = await createTestContact(page.request, {
      firstname: `E2ENetworkBob${suffix}`,
      lastname: 'Graph',
    });
    const aliceName = `${alice.firstname} ${alice.lastname}`;
    const bobName = `${bob.firstname} ${bob.lastname}`;
    let edge: { id: string } | undefined;

    try {
      edge = await seedSiblingEdge(page.request, alice, bob);

      // The seeded edge is real graph data: the ego graph from Alice contains
      // exactly Alice + Bob and one relationship edge with the seeded ID and
      // direction. The full graph contains the same edge.
      const ego = await getJson<GraphResponse>(
        page.request,
        `/graph?from=${encodeURIComponent(alice.uid ?? '')}&depth=1`,
      );
      expect(ego.scoped).toBe(true);
      expect(ego.from_vcard_uid).toBe(alice.uid);
      expect(ego.depth).toBe(1);
      expect(ego.nodes.map((n) => n.id).sort()).toEqual([`c-${alice.ID}`, `c-${bob.ID}`].sort());
      const egoRelationshipEdges = ego.edges.filter((e) => e.type === 'relationship');
      expect(egoRelationshipEdges).toHaveLength(1);
      expect(egoRelationshipEdges[0]).toMatchObject({
        id: edge.id,
        source: `c-${alice.ID}`,
        target: `c-${bob.ID}`,
        label: 'sibling_of',
      });

      const full = await getJson<GraphResponse>(page.request, '/graph?full=true');
      expect(full.edges.filter((e) => e.type === 'relationship')).toContainEqual(
        expect.objectContaining({
          id: edge.id,
          source: `c-${alice.ID}`,
          target: `c-${bob.ID}`,
          label: 'sibling_of',
        }),
      );

      // The page opens on the worker user's own ego-network. Load the whole
      // account so the two seeded contacts are available to the contact
      // filter (the supported UI equivalent of the issue's ?from= anchor).
      await page.goto('/network');
      await waitForLoading(page);
      await page.getByRole('switch', { name: 'Show entire network' }).click();

      const list = networkListView(page);
      await expect(list.getByRole('heading', { name: 'Network list view' })).toBeVisible();
      await expect(contactButton(list, aliceName)).toBeVisible({
        timeout: 15000,
      });
      await expect(contactButton(list, bobName)).toBeVisible();

      // The list fallback describes the relationship from each contact's own
      // perspective (sibling_of is symmetric, so both read "Sibling"). This is
      // the accessible text alternative to the force-graph canvas.
      const aliceRow = contactRow(list, aliceName);
      const bobRow = contactRow(list, bobName);
      await expect(aliceRow).toContainText(`Sibling: ${bobName}`);
      await expect(bobRow).toContainText(`Sibling: ${aliceName}`);

      // Center on Alice: the supported contact filter narrows the rendered
      // graph (canvas summary + list) to Alice and her direct connection.
      const centerOn = page.getByRole('combobox', {
        name: 'Center on Contact',
      });
      await centerOn.click();
      await centerOn.fill(aliceName);
      await page.getByRole('option', { name: aliceName, exact: true }).click();

      await expect(
        page.getByRole('img', {
          name: /Network diagram: 2 contacts, 0 activities, 0 circles, 1 connection/,
        }),
      ).toBeVisible();
      await expect(contactButton(list, aliceName)).toBeVisible();
      await expect(contactButton(list, bobName)).toBeVisible();

      // Navigate from Bob's node in the list fallback into his contact page.
      await contactButton(list, bobName).click();
      await expect(page).toHaveURL(new RegExp(`/contacts/${bob.ID}$`));
      await expect(page.getByRole('heading', { name: bobName })).toBeVisible({
        timeout: 15000,
      });

      // And the other side of the edge is listed in Bob's Connections panel;
      // following it lands back on Alice.
      const bobConnections = connectionsCard(page);
      await bobConnections.scrollIntoViewIfNeeded();
      await expect(bobConnections.getByText('1 connection')).toBeVisible({
        timeout: 15000,
      });
      await expect(bobConnections.getByText('(Sibling)')).toBeVisible();
      // The chain step is a MUI Link rendered as a button, not an anchor.
      const aliceLink = bobConnections.getByRole('button', {
        name: aliceName,
        exact: true,
      });
      await expect(aliceLink).toBeVisible();
      await aliceLink.click();
      await expect(page).toHaveURL(new RegExp(`/contacts/${alice.ID}$`));
      await expect(page.getByRole('heading', { name: aliceName })).toBeVisible({
        timeout: 15000,
      });
    } finally {
      if (edge) {
        await page.request.delete(`${API_BASE_URL}/relationship-edges/${edge.id}`).catch(() => {});
      }
      await deleteTestContact(page.request, alice.ID);
      await deleteTestContact(page.request, bob.ID);
    }
  });

  test("shows the seeded connection on the contact's Connections panel and links to the other contact", async ({
    page,
  }) => {
    const suffix = Date.now().toString();
    const alice = await createTestContact(page.request, {
      firstname: `E2EPanelAlice${suffix}`,
      lastname: 'Graph',
    });
    const bob = await createTestContact(page.request, {
      firstname: `E2EPanelBob${suffix}`,
      lastname: 'Graph',
    });
    const aliceName = `${alice.firstname} ${alice.lastname}`;
    const bobName = `${bob.firstname} ${bob.lastname}`;
    let edge: { id: string } | undefined;

    try {
      edge = await seedSiblingEdge(page.request, alice, bob);

      // The panel is backed by GET /graph/connections; assert that API first,
      // including the direction-aware display relation and the numeric ID the
      // link navigates to.
      const connections = await getJson<ConnectionsResponse>(
        page.request,
        `/graph/connections?from=${encodeURIComponent(alice.uid ?? '')}&depth=1`,
      );
      expect(connections.from_vcard_uid).toBe(alice.uid);
      expect(connections.depth).toBe(1);
      expect(connections.chains).toHaveLength(1);
      expect(connections.chains[0]).toMatchObject({
        target_id: bob.ID,
        target_vcard_uid: bob.uid,
        target_name: bobName,
        depth: 1,
      });
      expect(connections.chains[0].steps).toEqual([
        {
          contact_id: bob.ID,
          contact_vcard_uid: bob.uid,
          contact_name: bobName,
          relation: 'sibling_of',
        },
      ]);

      await page.goto(`/contacts/${alice.ID}`);
      await waitForLoading(page);

      // ConnectionsPanel defers its fetch until it scrolls near the viewport.
      const aliceConnections = connectionsCard(page);
      await aliceConnections.scrollIntoViewIfNeeded();
      await expect(aliceConnections.getByText('1 connection')).toBeVisible({
        timeout: 15000,
      });
      await expect(aliceConnections.getByText('(Sibling)')).toBeVisible();
      const bobLink = aliceConnections.getByRole('button', {
        name: bobName,
        exact: true,
      });
      await expect(bobLink).toBeVisible();

      await bobLink.click();
      await expect(page).toHaveURL(new RegExp(`/contacts/${bob.ID}$`));
      await expect(page.getByRole('heading', { name: bobName })).toBeVisible({
        timeout: 15000,
      });

      // The panel is symmetric for this edge: Bob sees Alice, and the link
      // navigates back.
      const bobConnections = connectionsCard(page);
      await bobConnections.scrollIntoViewIfNeeded();
      await expect(bobConnections.getByText('1 connection')).toBeVisible({
        timeout: 15000,
      });
      const aliceLink = bobConnections.getByRole('button', {
        name: aliceName,
        exact: true,
      });
      await expect(aliceLink).toBeVisible();

      await aliceLink.click();
      await expect(page).toHaveURL(new RegExp(`/contacts/${alice.ID}$`));
      await expect(page.getByRole('heading', { name: aliceName })).toBeVisible({
        timeout: 15000,
      });
    } finally {
      if (edge) {
        await page.request.delete(`${API_BASE_URL}/relationship-edges/${edge.id}`).catch(() => {});
      }
      await deleteTestContact(page.request, alice.ID);
      await deleteTestContact(page.request, bob.ID);
    }
  });
});
