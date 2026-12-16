// Issue #3748: after signing in, the web app may return to the page the user
// originally requested (for example /device?user_code=ABCD-EFGH). That target
// must stay a same-origin relative path so it can never become an open
// redirect (absolute URLs, protocol-relative //host, backslash variants and
// other schemes all fall back to the dashboard).
const SAFE_ORIGIN = 'https://mycorrhizal.invalid';

export function safeReturnPath(raw: unknown): string {
  if (typeof raw !== 'string' || raw === '') return '/';
  if (!raw.startsWith('/') || raw.startsWith('//') || raw.startsWith('/\\')) return '/';
  // Reject control characters and backslashes outright: URL parsers can
  // normalize some of them into an authority boundary in a browser.
  for (const ch of raw) {
    const code = ch.charCodeAt(0);
    if (code < 0x20 || code === 0x7f || ch === '\\') return '/';
  }
  let url: URL;
  try {
    url = new URL(raw, SAFE_ORIGIN);
  } catch {
    return '/';
  }
  if (url.origin !== SAFE_ORIGIN) return '/';
  // The login page itself is never a useful post-login destination.
  if (url.pathname === '/login' || url.pathname === '/register') return '/';
  return `${url.pathname}${url.search}${url.hash}`;
}

/** The current browser location as a path for startOidcLogin's default. */
export function currentLocationPath(): string {
  if (typeof window === 'undefined') return '/';
  const { pathname, search, hash } = window.location;
  if (typeof pathname !== 'string') return '/';
  return `${pathname}${typeof search === 'string' ? search : ''}${typeof hash === 'string' ? hash : ''}`;
}
