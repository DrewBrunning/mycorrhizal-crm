import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Internal theme gallery (#3055): its own Vite entry and build, never part of the
// shipped app. `vite.config.ts` builds only index.html (no `gallery` input) and
// registers the service worker; this config builds only gallery.html into
// `build-gallery/` with no PWA plugin, no API proxy and no backend.
// `scripts/check-gallery-excluded.mjs` proves the production build stays clean.
//
//   cd frontend && npx vite build --config vite.gallery.config.ts   (CI / screenshots)
//   cd frontend && npx vite --config vite.gallery.config.ts          (humans: .claude/launch.json frontend-gallery)
export default defineConfig({
  plugins: [react()],
  server: { port: 7310, strictPort: true, host: 'localhost' },
  preview: { port: 7310, strictPort: true },
  build: {
    outDir: 'build-gallery',
    emptyOutDir: true,
    rollupOptions: { input: 'gallery.html' },
  },
});
