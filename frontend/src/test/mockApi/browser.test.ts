import { describe, expect, test, vi } from 'vitest';

const { setupWorker } = vi.hoisted(() => ({
  setupWorker: vi.fn((..._handlers: unknown[]) => ({ start: vi.fn() })),
}));

vi.mock('msw/browser', () => ({ setupWorker }));

describe('browser mock API entry', () => {
  test('creates the browser worker with the shared handlers', async () => {
    const { worker } = await import('./browser');
    const { handlers } = await import('./handlers');
    expect(setupWorker).toHaveBeenCalledWith(...handlers);
    expect(worker).toEqual({ start: expect.any(Function) });
  });
});
