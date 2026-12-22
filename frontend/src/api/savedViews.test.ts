import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, setupMswServer } from '../test/mswServer';
import {
  createSavedContactView,
  deleteSavedContactView,
  listSavedContactViews,
  renameSavedContactView,
  type SavedContactView,
  type SavedContactViewInput,
} from './savedViews';

setupMswServer();

const view: SavedContactView = {
  id: 'view-1',
  name: 'Favorites in Family',
  search: '',
  circle_id: 'circle-1',
  circle_name: 'Family',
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
  circle_id: view.circle_id,
  favorites: view.favorites,
  has_contact_info: view.has_contact_info,
  include_archived: view.include_archived,
  sort: view.sort,
  order: view.order,
};

describe('listSavedContactViews', () => {
  test('GETs /contact-views and returns the array (empty when absent)', async () => {
    const calls = mockApi(
      'get',
      '/contact-views',
      { contact_views: [view] },
      {
        url: '/api/v1/contact-views',
        body: undefined,
      },
    );
    await expect(listSavedContactViews()).resolves.toEqual([view]);
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/contact-views');

    mockApi('get', '/contact-views', {});
    await expect(listSavedContactViews()).resolves.toEqual([]);
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'get',
      '/contact-views',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(listSavedContactViews()).rejects.toMatchObject({
      code: 'ALREADY_EXISTS',
      status: 409,
    });
  });
});

describe('createSavedContactView', () => {
  test('POSTs the input and unwraps contact_view', async () => {
    const calls = mockApi(
      'post',
      '/contact-views',
      { message: 'Saved view created', contact_view: view },
      { url: '/api/v1/contact-views', body: input },
    );
    await expect(createSavedContactView(input)).resolves.toEqual(view);
    expect(calls[0].method).toBe('POST');
    expect(calls[0].body).toEqual(input);
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'post',
      '/contact-views',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(createSavedContactView(input)).rejects.toMatchObject({ status: 409 });
  });
});

describe('renameSavedContactView', () => {
  test('PATCHes only the name and returns the raw view', async () => {
    const calls = mockApi('patch', '/contact-views/view-1', view, {
      url: '/api/v1/contact-views/view-1',
      body: { name: 'New name' },
    });
    await expect(renameSavedContactView('view-1', 'New name')).resolves.toEqual(view);
    expect(calls[0].method).toBe('PATCH');
    expect(calls[0].body).toEqual({ name: 'New name' });
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'patch',
      '/contact-views/view-1',
      errorEnvelope(409, 'ALREADY_EXISTS', 'Saved view already exists'),
    );
    await expect(renameSavedContactView('view-1', 'x')).rejects.toMatchObject({ status: 409 });
  });
});

describe('deleteSavedContactView', () => {
  test('DELETEs the id', async () => {
    const calls = mockApi(
      'delete',
      '/contact-views/view-1',
      { message: 'Saved view deleted' },
      { url: '/api/v1/contact-views/view-1', body: undefined },
    );
    await deleteSavedContactView('view-1');
    expect(calls[0].method).toBe('DELETE');
    expect(calls[0].url).toBe('/api/v1/contact-views/view-1');
  });

  test('throws a parsed ApiError on failure', async () => {
    mockApi(
      'delete',
      '/contact-views/view-1',
      errorEnvelope(404, 'NOT_FOUND', 'Saved view not found'),
    );
    await expect(deleteSavedContactView('view-1')).rejects.toMatchObject({ status: 404 });
  });
});
