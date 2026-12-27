// Issue #4138: the browser Mock Service Worker entry, dynamically imported
// from src/index.tsx only when Vite is in dev mode with VITE_MOCK_API=1.
import { setupWorker } from 'msw/browser';
import { handlers } from './handlers';

export const worker = setupWorker(...handlers);
