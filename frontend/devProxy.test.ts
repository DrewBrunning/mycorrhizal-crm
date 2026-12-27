import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, test } from 'vitest';

import { DEFAULT_DEV_PROXY_TARGET, devProxy } from './devProxy';

// Issue #4136: the dev proxy must mirror the backend locations production
// nginx routes. Derive them from docker/nginx.conf rather than hand-keeping a
// second list, so adding a new backend path to nginx fails here until the dev
// server proxies it too.
const NGINX_CONF = readFileSync(join(__dirname, '..', 'docker', 'nginx.conf'), 'utf8');

function backendProxyPathsFromNginx(conf: string): string[] {
  const lines = conf.split('\n');
  const paths: string[] = [];
  for (let i = 0; i < lines.length; i++) {
    const header = lines[i].trim().split(/\s+/);
    if (header.length < 3 || header[0] !== 'location' || header[header.length - 1] !== '{') {
      continue;
    }
    const path = header[1] === '=' ? header[2] : header[1];
    if (!path.startsWith('/')) continue;
    let depth = 1;
    const body: string[] = [];
    for (let j = i + 1; j < lines.length && depth > 0; j++) {
      depth += (lines[j].match(/\{/g)?.length ?? 0) - (lines[j].match(/\}/g)?.length ?? 0);
      if (depth > 0) body.push(lines[j]);
    }
    const text = body.join(' ').replace(/\s+/g, ' ');
    const proxied = text.includes('proxy_pass http://127.0.0.1:8081');
    const discoveryRedirect =
      text.includes('return 301 /carddav/') || text.includes('return 301 /caldav/');
    if (!proxied && !discoveryRedirect) continue;
    if (path.startsWith('/.well-known')) {
      paths.push('/.well-known');
    } else {
      paths.push(`/${path.split('/').filter(Boolean)[0]}`);
    }
  }
  return [...new Set(paths)].sort();
}

describe('devProxy (#2364)', () => {
  test('proxies every backend path production nginx routes (#4136)', () => {
    const expected = ['/.well-known', '/api', '/caldav', '/carddav', '/health', '/mcp'];
    const p = devProxy();
    expect(Object.keys(p).sort()).toEqual(expected);
    for (const rule of Object.values(p)) {
      expect(rule.target).toBe(DEFAULT_DEV_PROXY_TARGET);
      expect(rule.target).toBe('http://localhost:8080');
      expect(rule.changeOrigin).toBe(false);
    }
    expect(backendProxyPathsFromNginx(NGINX_CONF)).toEqual(expected);
  });

  test('honours an override and trims trailing slashes for every proxied path', () => {
    const p = devProxy('http://localhost:9090//');
    for (const rule of Object.values(p)) {
      expect(rule.target).toBe('http://localhost:9090');
    }
  });

  test('vite config wires the proxy and .env.example defaults to same-origin', () => {
    const cfg = readFileSync(join(__dirname, 'vite.config.ts'), 'utf8');
    expect(cfg).toContain('proxy: devProxy(');
    const env = readFileSync(join(__dirname, '.env.example'), 'utf8');
    expect(env).toMatch(/^VITE_API_URL=$/m);
  });
});
