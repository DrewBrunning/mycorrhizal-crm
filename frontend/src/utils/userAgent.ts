// Human-readable browser/platform names for the raw User-Agent captured on a
// session (issue #1793). The sessions table used to show the full UA string
// ("Mozilla/5.0 ... HeadlessChrome/153 ..."), which is not a device name.
//
// Deliberately small: a handful of browser/platform tokens, no UA database.
// Returns "" when nothing recognisable is present, so the caller can fall back
// to its own "unknown device" wording while still offering the raw string.

export interface UserAgentDescription {
  browser: string;
  platform: string;
  label: string;
}

// The first `parts` dot-separated numbers after the token ("153", "1.10").
function versionAfter(userAgent: string, token: string, parts: number): string {
  const index = userAgent.indexOf(token);
  if (index < 0) return '';
  const rest = userAgent.slice(index + token.length);
  const match = /^[\d.]*/.exec(rest)?.[0] ?? '';
  return match.split('.').slice(0, parts).filter(Boolean).join('.');
}

export function describeUserAgent(userAgent: string): UserAgentDescription {
  const browserToken = (() => {
    // The Android app's own agent (issue #4025).
    if (userAgent.startsWith('Mycorrhizal/')) {
      return { name: 'Mycorrhizal', token: 'Mycorrhizal/' };
    }
    // iOS browsers are WebKit shells whose UA also carries "Safari/"; their own
    // token comes first so Chrome/Firefox/Edge on iOS are not "Safari". Kept
    // in step with backend services.DefaultCredentialLabel.
    if (userAgent.includes('CriOS/')) return { name: 'Chrome', token: 'CriOS/' };
    if (userAgent.includes('FxiOS/')) return { name: 'Firefox', token: 'FxiOS/' };
    if (userAgent.includes('EdgiOS/')) return { name: 'Edge', token: 'EdgiOS/' };
    if (userAgent.includes('Edg/')) return { name: 'Edge', token: 'Edg/' };
    if (userAgent.includes('OPR/')) return { name: 'Opera', token: 'OPR/' };
    if (userAgent.includes('SamsungBrowser/')) {
      return { name: 'Samsung Internet', token: 'SamsungBrowser/' };
    }
    if (userAgent.includes('Firefox/')) return { name: 'Firefox', token: 'Firefox/' };
    if (userAgent.includes('Chrome/')) return { name: 'Chrome', token: 'Chrome/' };
    if (userAgent.includes('Safari/')) return { name: 'Safari', token: 'Version/' };
    return null;
  })();

  let browser = '';
  if (browserToken) {
    // The app is released by major.minor; browsers are known by major alone.
    const parts = browserToken.name === 'Mycorrhizal' ? 2 : 1;
    const version = versionAfter(userAgent, browserToken.token, parts);
    browser = version ? `${browserToken.name} ${version}` : browserToken.name;
  }

  let platform = '';
  if (userAgent.includes('Windows')) platform = 'Windows';
  else if (userAgent.includes('iPhone')) platform = 'iPhone';
  else if (userAgent.includes('iPad')) platform = 'iPad';
  else if (userAgent.includes('Android')) platform = 'Android';
  else if (userAgent.includes('CrOS')) platform = 'Chrome OS';
  else if (userAgent.includes('Mac OS X') || userAgent.includes('Macintosh')) platform = 'macOS';
  else if (userAgent.includes('Linux')) platform = 'Linux';

  const label = browser && platform ? `${browser} on ${platform}` : browser || platform || '';

  return { browser, platform, label };
}

/** Short label like "Chrome 153 on Linux", or "" when unrecognisable. */
export function formatUserAgent(userAgent: string): string {
  return describeUserAgent(userAgent).label;
}
