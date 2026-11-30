// The gallery entry is never imported by the app; this pins its mount contract:
// it renders into #root when present and does nothing when the host page has none.
import { afterEach, expect, test, vi } from 'vitest';

const renderGallery = vi.fn();
const createRoot = vi.fn(() => ({ render: renderGallery }));

vi.mock('react-dom/client', () => ({ createRoot }));

afterEach(() => {
  vi.resetModules();
  document.body.innerHTML = '';
  renderGallery.mockClear();
  createRoot.mockClear();
});

test('mounts the gallery into #root with the query-forced theme', async () => {
  document.body.innerHTML = '<div id="root"></div>';
  await import('./main');

  expect(createRoot).toHaveBeenCalledOnce();
  expect(renderGallery).toHaveBeenCalledOnce();
  const tree = renderGallery.mock.calls[0][0];
  expect(tree.props.children.props.forced).toEqual({ themeId: 'mycorrhizal', mode: 'light' });
});

test('does nothing when the page has no #root', async () => {
  await import('./main');
  expect(createRoot).not.toHaveBeenCalled();
});
