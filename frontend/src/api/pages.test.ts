import { expect, test, vi } from 'vitest';
import { fetchAllPages } from './pages';

test('follows next_cursor until it is empty or missing', async () => {
  const fetchPage = vi
    .fn()
    .mockResolvedValueOnce({ items: [1], next_cursor: 'a' })
    .mockResolvedValueOnce({ items: [2], next_cursor: 'b' })
    .mockResolvedValueOnce({ items: [3] });

  await expect(fetchAllPages(fetchPage)).resolves.toEqual([1, 2, 3]);
  expect(fetchPage.mock.calls).toEqual([[undefined], ['a'], ['b']]);
});

test('rejects instead of looping when the server repeats a cursor', async () => {
  const fetchPage = vi.fn().mockResolvedValue({ items: [1], next_cursor: 'a' });

  await expect(fetchAllPages(fetchPage)).rejects.toThrow('repeated page cursor');
  expect(fetchPage).toHaveBeenCalledTimes(2);
});
