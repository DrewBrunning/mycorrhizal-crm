// Issue #3511: the graph request contract runs through msw. ADR 0043 decision
// 2: entity nodes are strictly opt-in, so the default request is byte-for-byte
// what it was before entities existed.
import { expect, test } from 'vitest';
import { mockApi, NO_BODY, setupMswServer } from '../test/mswServer';
import { getGraph } from './graph';

setupMswServer();

const EMPTY_GRAPH = { nodes: [], edges: [] };

test('the default request does not ask for entities', async () => {
  const calls = mockApi('get', '/graph', EMPTY_GRAPH, {
    url: '/api/v1/graph?full=false',
    body: NO_BODY,
  });
  await getGraph();
  expect(calls[0].url).toBe('/api/v1/graph?full=false');
});

test('includeEntities adds include_entities=true to the ego or full request', async () => {
  const ego = mockApi('get', '/graph', EMPTY_GRAPH, {
    url: '/api/v1/graph?full=false&include_entities=true',
    body: NO_BODY,
  });
  await getGraph({ includeEntities: true });
  expect(ego[0].url).toBe('/api/v1/graph?full=false&include_entities=true');

  const full = mockApi('get', '/graph', EMPTY_GRAPH, {
    url: '/api/v1/graph?full=true&include_entities=true',
    body: NO_BODY,
  });
  await getGraph({ full: true, includeEntities: true });
  expect(full[0].url).toBe('/api/v1/graph?full=true&include_entities=true');
});
