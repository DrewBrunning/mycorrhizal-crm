import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, setupMswServer } from '../test/mswServer';
import {
  createSavedContactView,
  deleteSavedContactView,
  listSavedContactViews,
  type SavedContactView,
  type SavedContactViewInput,
  updateSavedContactView,
} from './savedViews';

setupMswServer();

const view: SavedContactView = {
  id: 'view-1',
  name: 'Favorites in Family',
  search: '',
  circle: 'Family',
  favorites: true,
  has_contact_info: false,
  include_archived: false,
  sort: 'updated_at',
  order: 'desc',
  created_at: '2026-01-01T00:00:00Z',
  updated_at: '2026-01-01T00:00:00Z',
};

const input: SavedContactViewInput = {
  name: view.name,
  search: view.search,
  circle: view.circle,
  favorites: view.favorites,
  has_contact_info: view.has_contact_info,
  include_archived: view.include_archived,
  sort: view.sort,
  order: view.order,
};

describe('listSavedContactViews', () => {
  test('GETs /saved-views and returns the array (empty when absent)', async () => {
    const calls = mockApi(
      'get',
      '/saved-views',
      { saved_views: [view] },
      {
        url: '/api/v1/saved-views',
        body: undefined,
      },
    );
    await expect(listSavedContactViews()).resolves.toEqual([view]);
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/saved-views');

    mockApi('get', '/saved-views', {});
    await expect(listSavedContactViews()).resolves.toEqual([]);
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'get',
      '/saved-views',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(listSavedContactViews()).rejects.toMatchObject({
      code: 'ALREADY_EXISTS',
      status: 409,
    });
  });
});

describe('createSavedContactView', () => {
  test('POSTs the input and unwraps saved_view', async () => {
    const calls = mockApi(
      'post',
      '/saved-views',
      { message: 'Saved view created', saved_view: view },
      { url: '/api/v1/saved-views', body: input },
    );
    await expect(createSavedContactView(input)).resolves.toEqual(view);
    expect(calls[0].method).toBe('POST');
    expect(calls[0].body).toEqual(input);
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'post',
      '/saved-views',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(createSavedContactView(input)).rejects.toMatchObject({ status: 409 });
  });
});

describe('updateSavedContactView', () => {
  test('PUTs to the id and returns the raw view', async () => {
    const calls = mockApi('put', '/saved-views/view-1', view, {
      url: '/api/v1/saved-views/view-1',
      body: input,
    });
    await expect(updateSavedContactView('view-1', input)).resolves.toEqual(view);
    expect(calls[0].method).toBe('PUT');
    expect(calls[0].body).toEqual(input);
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'put',
      '/saved-views/view-1',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(updateSavedContactView('view-1', input)).rejects.toMatchObject({ status: 409 });
  });
});

describe('deleteSavedContactView', () => {
  test('DELETEs the id', async () => {
    const calls = mockApi(
      'delete',
      '/saved-views/view-1',
      { message: 'Saved view deleted' },
      { url: '/api/v1/saved-views/view-1', body: undefined },
    );
    await deleteSavedContactView('view-1');
    expect(calls[0].method).toBe('DELETE');
    expect(calls[0].url).toBe('/api/v1/saved-views/view-1');
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'delete',
      '/saved-views/view-1',
      errorEnvelope(404, 'NOT_FOUND', 'Saved view not found'),
    );
    await expect(deleteSavedContactView('view-1')).rejects.toMatchObject({ status: 404 });
  });
});
