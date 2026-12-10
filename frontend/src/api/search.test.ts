// Issue #3511: msw request contracts replace the hand-rolled fetch stubs. The
// handler only matches the exact path+query the endpoint should send, so a
// drift in searchAll/rebuildSearchIndex fails here, not in production.
import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, NO_BODY, setupMswServer } from '../test/mswServer';
import { rebuildSearchIndex, searchAll } from './search';

setupMswServer();

describe('searchAll', () => {
  test('requests /search with the query and parses grouped results', async () => {
    const calls = mockApi(
      'get',
      '/search',
      {
        query: 'symphony',
        contacts: [{ id: 7, uid: 'c-7', firstname: 'Wolfgang' }],
        notes: [],
        activities: [],
        entities: [
          { id: 'e-1', kind: 'organisation', name: 'Symphony Hall', sensitivity: 'normal' },
        ],
      },
      { url: '/api/v1/search?q=symphony', body: NO_BODY },
    );

    const result = await searchAll('symphony');
    expect(result.entities[0]).toEqual({
      id: 'e-1',
      kind: 'organisation',
      name: 'Symphony Hall',
      sensitivity: 'normal',
    });

    expect(calls).toHaveLength(1);
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/search?q=symphony');
    expect(result.contacts[0].firstname).toBe('Wolfgang');
  });

  test('encodes special characters in the query', async () => {
    const calls = mockApi(
      'get',
      '/search',
      {
        query: 'it is "great"',
        contacts: [],
        notes: [],
        activities: [],
        entities: [],
      },
      { url: '/api/v1/search?q=it+is+%22great%22', body: NO_BODY },
    );

    await searchAll('it is "great"');

    expect(calls[0].url).toBe('/api/v1/search?q=it+is+%22great%22');
  });

  test('maps a 403 envelope to an ApiError', async () => {
    mockApi('get', '/search', errorEnvelope(403, 'FORBIDDEN', 'nope'), {
      url: '/api/v1/search?q=q',
      body: NO_BODY,
    });

    await expect(searchAll('q')).rejects.toMatchObject({ status: 403, code: 'FORBIDDEN' });
  });
});

describe('rebuildSearchIndex', () => {
  test('POSTs to the admin rebuild endpoint', async () => {
    const calls = mockApi(
      'post',
      '/admin/search/rebuild',
      { message: 'Search index rebuilt' },
      {
        url: '/api/v1/admin/search/rebuild',
        body: NO_BODY,
      },
    );

    await rebuildSearchIndex();

    expect(calls).toHaveLength(1);
    expect(calls[0].method).toBe('POST');
    expect(calls[0].url).toBe('/api/v1/admin/search/rebuild');
    expect(calls[0].body).toBeUndefined();
  });
});
