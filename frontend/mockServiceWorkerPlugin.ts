// Issue #4138: serve msw's mockServiceWorker.js from node_modules in mock-mode
// dev only. Putting the file in public/ would ship it to production; instead
// this Vite plugin answers the worker-script request on the dev server, and
// `apply: 'serve'` keeps it out of builds entirely.
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import type { Plugin } from 'vite';

const WORKER_PATH = '/mockServiceWorker.js';

export function mockServiceWorkerPlugin(): Plugin {
  let workerScript: string | undefined;
  return {
    name: 'mock-service-worker',
    apply: 'serve',
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const pathname = new URL(request.url ?? '/', 'http://localhost').pathname;
        if (pathname !== WORKER_PATH) {
          next();
          return;
        }
        if (workerScript === undefined) {
          const require = createRequire(import.meta.url);
          workerScript = readFileSync(require.resolve('msw/mockServiceWorker.js'), 'utf8');
        }
        response.writeHead(200, {
          'Cache-Control': 'no-cache',
          'Content-Type': 'application/javascript; charset=utf-8',
          'Service-Worker-Allowed': '/',
        });
        response.end(workerScript);
      });
    },
  };
}
