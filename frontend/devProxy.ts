// Issue #2364: dev-server proxy so the split-port dev setup (Vite on :7300,
// API on :8080) is same-origin from the browser's point of view. Image
// responses carry `Cross-Origin-Resource-Policy: same-origin` (ADR 0040) and
// that header is deliberately NOT relaxed anywhere; proxying is what lets the
// browser load them. Production gets the same shape from nginx.
//
// Only the dev server (`vite serve`) reads this; builds ignore `server.proxy`.
export const DEFAULT_DEV_PROXY_TARGET = 'http://localhost:8080';

// Issue #4136: mirror every backend location production nginx routes (MCP,
// CardDAV/CalDAV discovery) so the split-port dev server never answers them
// with the SPA fallback. No app route starts with any of these prefixes.
export const DEV_PROXY_PATHS = [
  '/.well-known',
  '/api',
  '/caldav',
  '/carddav',
  '/health',
  '/mcp',
] as const;

export function devProxy(target?: string, mockMode = false) {
  // Issue #4138: mock mode must never reach a real backend, so the proxy is
  // disabled entirely.
  if (mockMode) return {};
  const origin = (target || DEFAULT_DEV_PROXY_TARGET).replace(/\/+$/, '');
  return Object.fromEntries(
    DEV_PROXY_PATHS.map((p) => [p, { target: origin, changeOrigin: false }]),
  );
}
