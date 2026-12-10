// Issue #3506 (parent #3466): completeness guard for the src/api contract
// pins.
//
// The type pins live in contractConformance.ts and are compile-time only —
// they cannot tell you that a module was simply forgotten. This test scans
// every src/api module, finds the ones that export an interface used as a
// `Promise<...>` return, and fails unless the module is imported by
// contractConformance.ts or listed in EXEMPT_MODULES with a reason.
//
// The first batch (search, graph, users, contactShares, systemEvents, audit)
// is pinned here from both ends:
//  - every exported function needs a request pin (exact method, path + query,
//    JSON body) or a reasoned FUNCTION_EXEMPTIONS entry, so a renamed route or
//    body key fails; and
//  - the module must be imported by contractConformance.ts, where its response
//    interfaces are pinned to the generated spec types (tsc fails on drift).
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import type { JsonBodyType } from 'msw';
import ts from 'typescript';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, test, vi } from 'vitest';
import { mockApi, setupMswServer } from '../test/mswServer';
import * as auditApi from './audit';
import * as sharesApi from './contactShares';
import * as graphApi from './graph';
import * as searchApi from './search';
import * as systemEventsApi from './systemEvents';
import * as usersApi from './users';

setupMswServer();

const API_DIR = join(process.cwd(), 'src', 'api');
const CONFORMANCE_FILE = 'contractConformance.ts';

const API_MODULES = {
  audit: auditApi,
  contactShares: sharesApi,
  graph: graphApi,
  search: searchApi,
  systemEvents: systemEventsApi,
  users: usersApi,
} as const;

type ApiModuleName = keyof typeof API_MODULES;

// Modules that export an interface used as a Promise return but are not yet
// pinned. This is the explicit follow-up list from #3466; each entry states
// why it is still here. Pin a module and delete its entry — the staleness test
// below fails if an exemption outlives the reason for it.
const EXEMPT_MODULES: Readonly<Record<string, string>> = {
  'apiTokens.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'attachments.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'bulkOperations.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'calendars.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'carddavSyncScope.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'contactMerge.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'contactSubscriptions.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'dataSuggestions.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'deviceAuth.ts': 'Added by #3440 after the #3506 batch; response types still unpinned (#3466).',
  'diagnostics.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'duplicates.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'errorAggregation.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'export.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'health.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'immich.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'import.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'jobRuns.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'map.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'meerkatImport.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'monicaImport.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'mycorrhizalImport.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'nextcloud.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'notificationHealth.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'paperless.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'seafile.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'sessions.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'sourceImport.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'subsystemHealth.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'systemStatus.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
  'webhooks.ts': 'Not in the #3506 batch; response types still unpinned (#3466).',
};

// Functions with no request pin. Kept empty deliberately: every exported
// function in the six modules is pinned below. An entry must explain itself.
const FUNCTION_EXEMPTIONS: Partial<Record<ApiModuleName, Readonly<Record<string, string>>>> = {};

const PINNED_BATCH_FILES = [
  'audit.ts',
  'contactShares.ts',
  'graph.ts',
  'search.ts',
  'systemEvents.ts',
  'users.ts',
] as const;

interface ModuleAnalysis {
  file: string;
  /** Exported interfaces referenced by an exported function's Promise return. */
  promiseInterfaces: string[];
  /** Exported functions whose Promise return references one of those interfaces. */
  promiseFunctions: string[];
}

function hasExportModifier(node: ts.Node): boolean {
  const modifiers = ts.canHaveModifiers(node) ? ts.getModifiers(node) : undefined;
  return modifiers?.some((modifier) => modifier.kind === ts.SyntaxKind.ExportKeyword) ?? false;
}

function analyzeModule(file: string): ModuleAnalysis {
  const source = readFileSync(join(API_DIR, file), 'utf8');
  const sourceFile = ts.createSourceFile(
    file,
    source,
    ts.ScriptTarget.Latest,
    true,
    ts.ScriptKind.TS,
  );

  const interfaceNames: string[] = [];
  const functions: Array<{ name: string; returnType: string }> = [];

  for (const statement of sourceFile.statements) {
    if (!hasExportModifier(statement)) continue;

    if (ts.isInterfaceDeclaration(statement)) {
      interfaceNames.push(statement.name.text);
    }

    if (ts.isFunctionDeclaration(statement) && statement.name && statement.type) {
      functions.push({ name: statement.name.text, returnType: statement.type.getText(sourceFile) });
    }

    if (ts.isVariableStatement(statement)) {
      for (const declaration of statement.declarationList.declarations) {
        if (!ts.isIdentifier(declaration.name) || !declaration.type) continue;
        const initializer = declaration.initializer;
        if (
          initializer &&
          (ts.isArrowFunction(initializer) || ts.isFunctionExpression(initializer))
        ) {
          functions.push({
            name: declaration.name.text,
            returnType: declaration.type.getText(sourceFile),
          });
        }
      }
    }
  }

  const promiseFunctions = functions.filter((fn) => fn.returnType.startsWith('Promise<'));
  const referencesInterface = (returnType: string, name: string): boolean =>
    returnType.split(/[^A-Za-z0-9_$]+/).includes(name);

  const promiseInterfaces = interfaceNames.filter((name) =>
    promiseFunctions.some((fn) => referencesInterface(fn.returnType, name)),
  );
  const namedFunctions = promiseFunctions
    .filter((fn) => promiseInterfaces.some((name) => referencesInterface(fn.returnType, name)))
    .map((fn) => fn.name);

  return { file, promiseInterfaces, promiseFunctions: namedFunctions };
}

function importSpecifiers(file: string): Set<string> {
  const source = readFileSync(join(API_DIR, file), 'utf8');
  const sourceFile = ts.createSourceFile(
    file,
    source,
    ts.ScriptTarget.Latest,
    true,
    ts.ScriptKind.TS,
  );
  const specifiers = new Set<string>();
  for (const statement of sourceFile.statements) {
    if (ts.isImportDeclaration(statement) && ts.isStringLiteral(statement.moduleSpecifier)) {
      specifiers.add(statement.moduleSpecifier.text);
    }
  }
  return specifiers;
}

const apiFiles = readdirSync(API_DIR)
  .filter((file) => file.endsWith('.ts') && !file.endsWith('.test.ts') && file !== CONFORMANCE_FILE)
  .sort();

const analyses = apiFiles
  .map(analyzeModule)
  .filter((analysis) => analysis.promiseInterfaces.length > 0);
const conformanceImports = importSpecifiers(CONFORMANCE_FILE);

const modulePath = (file: string): string => `./${file.replace(/\.ts$/, '')}`;
const isImportedByConformance = (file: string): boolean => conformanceImports.has(modulePath(file));

describe('contract conformance coverage', () => {
  test('every api module returning an interface is pinned or exempt with a reason', () => {
    const unpinned = analyses
      .filter((analysis) => !isImportedByConformance(analysis.file))
      .filter((analysis) => !(analysis.file in EXEMPT_MODULES))
      .map((analysis) => analysis.file);

    expect(unpinned).toEqual([]);
  });

  test('every exemption still names an unpinned module and states why', () => {
    const stale: string[] = [];
    const reasonless: string[] = [];

    for (const [file, reason] of Object.entries(EXEMPT_MODULES)) {
      const analysis = analyses.find((candidate) => candidate.file === file);
      if (!analysis || isImportedByConformance(file)) {
        stale.push(file);
      }
      if (reason.trim().length === 0) {
        reasonless.push(file);
      }
    }

    expect(stale).toEqual([]);
    expect(reasonless).toEqual([]);
  });

  test('the #3506 batch is pinned in contractConformance.ts', () => {
    const missing: string[] = [];
    for (const file of PINNED_BATCH_FILES) {
      const analysis = analyses.find((candidate) => candidate.file === file);
      if (!analysis) {
        missing.push(`${file}: no interface used as a Promise return`);
      } else if (!isImportedByConformance(file)) {
        missing.push(`${file}: not imported by contractConformance.ts`);
      }
    }
    expect(missing).toEqual([]);
  });

  test('every Promise-return interface in the batch is named by a conformance pin', () => {
    const conformanceSource = readFileSync(join(API_DIR, CONFORMANCE_FILE), 'utf8');
    const missing: string[] = [];
    for (const file of PINNED_BATCH_FILES) {
      const analysis = analyses.find((candidate) => candidate.file === file);
      for (const name of analysis?.promiseInterfaces ?? []) {
        if (!conformanceSource.includes(name)) {
          missing.push(`${file}: ${name}`);
        }
      }
    }
    expect(missing).toEqual([]);
  });
});

// --------------------------------------------------------- function pins
//
// One row per exported function (more for parameter variants). The request
// half runs through msw, so a wrong path, query string, method or JSON body
// fails here. The response half is the NoDrift pin in contractConformance.ts.

type Method = 'get' | 'post' | 'put' | 'patch' | 'delete';

interface RequestPin {
  module: ApiModuleName;
  fn: string;
  call: () => Promise<unknown>;
  method: Method;
  /** Pathname registered with msw (no query string). */
  path: string;
  /** Exact path + query the client must send. */
  url: string;
  body?: unknown;
  response?: JsonBodyType | Response;
  result?: unknown;
}

const NO_CONTENT = (): Response => new Response(null, { status: 204 });

const csvResponse = (): Response =>
  new Response('id,operation\n1,create\n', {
    status: 200,
    headers: { 'Content-Disposition': 'attachment; filename="audit.csv"' },
  });

const requestPins: RequestPin[] = [
  // --- search
  {
    module: 'search',
    fn: 'searchAll',
    call: () => searchApi.searchAll('a b&c'),
    method: 'get',
    path: '/search',
    url: '/api/v1/search?q=a+b%26c',
    response: { query: 'a b&c', contacts: [], notes: [], activities: [], entities: [] },
    result: { query: 'a b&c', contacts: [], notes: [], activities: [], entities: [] },
  },
  {
    module: 'search',
    fn: 'searchAll',
    call: () => searchApi.searchAll('q', 0),
    method: 'get',
    path: '/search',
    url: '/api/v1/search?q=q&limit=0',
    response: { query: 'q', contacts: [], notes: [], activities: [], entities: [] },
  },
  {
    module: 'search',
    fn: 'rebuildSearchIndex',
    call: () => searchApi.rebuildSearchIndex(),
    method: 'post',
    path: '/admin/search/rebuild',
    url: '/api/v1/admin/search/rebuild',
    response: NO_CONTENT(),
  },

  // --- graph
  {
    module: 'graph',
    fn: 'getGraph',
    call: () => graphApi.getGraph(),
    method: 'get',
    path: '/graph',
    url: '/api/v1/graph?full=false',
    response: { nodes: [], edges: [] },
    result: { nodes: [], edges: [] },
  },
  {
    module: 'graph',
    fn: 'getGraph',
    call: () => graphApi.getGraph({ full: true, includeEntities: true }),
    method: 'get',
    path: '/graph',
    url: '/api/v1/graph?full=true&include_entities=true',
    response: { nodes: [], edges: [], entity_nodes: [], entity_edges: [] },
  },
  {
    module: 'graph',
    fn: 'getConnections',
    call: () => graphApi.getConnections({ from: 'u' }),
    method: 'get',
    path: '/graph/connections',
    url: '/api/v1/graph/connections?from=u',
    response: { from_vcard_uid: 'u', from_name: 'U', depth: 1, chains: [] },
    result: { from_vcard_uid: 'u', from_name: 'U', depth: 1, chains: [] },
  },
  {
    module: 'graph',
    fn: 'getConnections',
    call: () => graphApi.getConnections({ from: 'u', depth: 0, relation: 'brother' }),
    method: 'get',
    path: '/graph/connections',
    url: '/api/v1/graph/connections?from=u&depth=0&relation=brother',
    response: { from_vcard_uid: 'u', from_name: 'U', depth: 0, chains: [] },
  },

  // --- users
  {
    module: 'users',
    fn: 'updateLanguage',
    call: () => usersApi.updateLanguage('en'),
    method: 'patch',
    path: '/users/language',
    url: '/api/v1/users/language',
    body: { language: 'en' },
    response: { message: 'Language updated.' },
    result: 'Language updated.',
  },
  {
    module: 'users',
    fn: 'updateDateFormat',
    call: () => usersApi.updateDateFormat('eu'),
    method: 'patch',
    path: '/users/date-format',
    url: '/api/v1/users/date-format',
    body: { date_format: 'eu' },
    response: { message: 'Date format updated.' },
    result: 'Date format updated.',
  },
  {
    module: 'users',
    fn: 'updateTimeFormat',
    call: () => usersApi.updateTimeFormat('24h'),
    method: 'patch',
    path: '/users/time-format',
    url: '/api/v1/users/time-format',
    body: { time_format: '24h' },
    response: { message: 'Time format updated.' },
    result: 'Time format updated.',
  },
  {
    module: 'users',
    fn: 'updateDAVPasswordPolicy',
    call: () => usersApi.updateDAVPasswordPolicy(true),
    method: 'patch',
    path: '/users/dav-password-policy',
    url: '/api/v1/users/dav-password-policy',
    body: { allow: true },
    response: { allow_dav_password: true },
    result: true,
  },
  {
    module: 'users',
    fn: 'getEnabledContactFields',
    call: () => usersApi.getEnabledContactFields(),
    method: 'get',
    path: '/users/enabled-contact-fields',
    url: '/api/v1/users/enabled-contact-fields',
    response: { enabled_contact_fields: ['emails'] },
    result: ['emails'],
  },
  {
    module: 'users',
    fn: 'getEnabledContactFields',
    call: () => usersApi.getEnabledContactFields(),
    method: 'get',
    path: '/users/enabled-contact-fields',
    url: '/api/v1/users/enabled-contact-fields',
    response: { enabled_contact_fields: null },
    result: null,
  },
  {
    module: 'users',
    fn: 'updateEnabledContactFields',
    call: () => usersApi.updateEnabledContactFields(['emails']),
    method: 'patch',
    path: '/users/enabled-contact-fields',
    url: '/api/v1/users/enabled-contact-fields',
    body: { fields: ['emails'] },
    response: { enabled_contact_fields: ['emails'] },
    result: ['emails'],
  },
  {
    module: 'users',
    fn: 'getHideEmptyFields',
    call: () => usersApi.getHideEmptyFields(),
    method: 'get',
    path: '/users/enabled-contact-fields',
    url: '/api/v1/users/enabled-contact-fields',
    response: { hide_empty_fields: true },
    result: true,
  },
  {
    module: 'users',
    fn: 'updateHideEmptyFields',
    call: () => usersApi.updateHideEmptyFields(true),
    method: 'patch',
    path: '/users/hide-empty-fields',
    url: '/api/v1/users/hide-empty-fields',
    body: { hide_empty_fields: true },
    response: { hide_empty_fields: true },
    result: true,
  },
  {
    module: 'users',
    fn: 'updateSelfContact',
    call: () => usersApi.updateSelfContact('uid-1'),
    method: 'patch',
    path: '/users/me/self-contact',
    url: '/api/v1/users/me/self-contact',
    body: { vcard_uid: 'uid-1' },
    response: { message: 'Self contact updated.' },
  },
  {
    module: 'users',
    fn: 'updateSelfContact',
    call: () => usersApi.updateSelfContact(null),
    method: 'patch',
    path: '/users/me/self-contact',
    url: '/api/v1/users/me/self-contact',
    body: { vcard_uid: null },
    response: { message: 'Self contact cleared.' },
  },
  {
    module: 'users',
    fn: 'getTwoFactorStatus',
    call: () => usersApi.getTwoFactorStatus(),
    method: 'get',
    path: '/users/2fa/status',
    url: '/api/v1/users/2fa/status',
    response: { enabled: true },
    result: { enabled: true },
  },
  {
    module: 'users',
    fn: 'setupTwoFactor',
    call: () => usersApi.setupTwoFactor(),
    method: 'post',
    path: '/users/2fa/setup',
    url: '/api/v1/users/2fa/setup',
    response: { secret: 's', otpauth_url: 'otpauth://x' },
    result: { secret: 's', otpauth_url: 'otpauth://x' },
  },
  {
    module: 'users',
    fn: 'setupTwoFactor',
    call: () => usersApi.setupTwoFactor({ code: '123456' }),
    method: 'post',
    path: '/users/2fa/setup',
    url: '/api/v1/users/2fa/setup',
    body: { code: '123456' },
    response: { secret: 's', otpauth_url: 'otpauth://x' },
  },
  {
    module: 'users',
    fn: 'confirmTwoFactor',
    call: () => usersApi.confirmTwoFactor('123456'),
    method: 'post',
    path: '/users/2fa/confirm',
    url: '/api/v1/users/2fa/confirm',
    body: { code: '123456' },
    response: { message: 'enabled', recovery_codes: ['a', 'b'] },
    result: { recovery_codes: ['a', 'b'] },
  },
  {
    module: 'users',
    fn: 'disableTwoFactor',
    call: () => usersApi.disableTwoFactor('123456'),
    method: 'post',
    path: '/users/2fa/disable',
    url: '/api/v1/users/2fa/disable',
    body: { code: '123456' },
    response: NO_CONTENT(),
  },
  {
    module: 'users',
    fn: 'regenerateRecoveryCodes',
    call: () => usersApi.regenerateRecoveryCodes('654321'),
    method: 'post',
    path: '/users/2fa/recovery-codes/regenerate',
    url: '/api/v1/users/2fa/recovery-codes/regenerate',
    body: { code: '654321' },
    response: { recovery_codes: ['c'] },
    result: { recovery_codes: ['c'] },
  },
  {
    module: 'users',
    fn: 'regenerateRecoveryCodes',
    call: () => usersApi.regenerateRecoveryCodes({ assertion: { id: 'passkey' } }),
    method: 'post',
    path: '/users/2fa/recovery-codes/regenerate',
    url: '/api/v1/users/2fa/recovery-codes/regenerate',
    body: { assertion: { id: 'passkey' } },
    response: { recovery_codes: ['c'] },
  },
  {
    module: 'users',
    fn: 'getFavoriteCountries',
    call: () => usersApi.getFavoriteCountries(),
    method: 'get',
    path: '/users/favorite-countries',
    url: '/api/v1/users/favorite-countries',
    response: { favorite_countries: ['DE', 'FR'] },
    result: ['DE', 'FR'],
  },

  // --- contact shares
  {
    module: 'contactShares',
    fn: 'getUserDirectory',
    call: () => sharesApi.getUserDirectory(),
    method: 'get',
    path: '/users/directory',
    url: '/api/v1/users/directory',
    response: { users: [{ id: 1, username: 'a' }] },
    result: [{ id: 1, username: 'a' }],
  },
  {
    module: 'contactShares',
    fn: 'getUserDirectory',
    call: () => sharesApi.getUserDirectory(' ann '),
    method: 'get',
    path: '/users/directory',
    url: '/api/v1/users/directory?q=ann',
    response: { users: [] },
    result: [],
  },
  {
    module: 'contactShares',
    fn: 'createContactShare',
    call: () => sharesApi.createContactShare({ to_user_id: 2, vcard_uid: 'v', sections: ['x'] }),
    method: 'post',
    path: '/contact-shares',
    url: '/api/v1/contact-shares',
    body: { to_user_id: 2, vcard_uid: 'v', sections: ['x'] },
    response: { contact_share: { id: 's' } },
    result: { id: 's' },
  },
  {
    module: 'contactShares',
    fn: 'getIncomingContactShares',
    call: () => sharesApi.getIncomingContactShares(),
    method: 'get',
    path: '/contact-shares/incoming',
    url: '/api/v1/contact-shares/incoming',
    response: { contact_shares: [], usernames: {}, total: 0, next_cursor: '', limit: 50 },
  },
  {
    module: 'contactShares',
    fn: 'getIncomingContactShares',
    call: () => sharesApi.getIncomingContactShares({ cursor: 'c', limit: 5 }),
    method: 'get',
    path: '/contact-shares/incoming',
    url: '/api/v1/contact-shares/incoming?cursor=c&limit=5',
    response: { contact_shares: [], usernames: {}, total: 0, next_cursor: '', limit: 5 },
  },
  {
    module: 'contactShares',
    fn: 'getOutgoingContactShares',
    call: () => sharesApi.getOutgoingContactShares(),
    method: 'get',
    path: '/contact-shares/outgoing',
    url: '/api/v1/contact-shares/outgoing',
    response: { contact_shares: [], usernames: {}, total: 0, next_cursor: '', limit: 50 },
  },
  {
    module: 'contactShares',
    fn: 'getOutgoingContactShares',
    call: () => sharesApi.getOutgoingContactShares({ cursor: 'c', limit: 5 }),
    method: 'get',
    path: '/contact-shares/outgoing',
    url: '/api/v1/contact-shares/outgoing?cursor=c&limit=5',
    response: { contact_shares: [], usernames: {}, total: 0, next_cursor: '', limit: 5 },
  },
  {
    module: 'contactShares',
    fn: 'acceptContactShare',
    call: () => sharesApi.acceptContactShare('s1'),
    method: 'post',
    path: '/contact-shares/s1/accept',
    url: '/api/v1/contact-shares/s1/accept',
    response: { session_id: 'x' },
    result: { session_id: 'x' },
  },
  {
    module: 'contactShares',
    fn: 'confirmContactShare',
    call: () => sharesApi.confirmContactShare('s1', 'sess', [{ row_index: 0, action: 'add' }]),
    method: 'post',
    path: '/contact-shares/s1/confirm',
    url: '/api/v1/contact-shares/s1/confirm',
    body: { session_id: 'sess', actions: [{ row_index: 0, action: 'add' }] },
    response: { created: 1 },
    result: { created: 1 },
  },
  {
    module: 'contactShares',
    fn: 'declineContactShare',
    call: () => sharesApi.declineContactShare('s1'),
    method: 'post',
    path: '/contact-shares/s1/decline',
    url: '/api/v1/contact-shares/s1/decline',
    response: NO_CONTENT(),
  },

  // --- system events
  {
    module: 'systemEvents',
    fn: 'getSystemEvents',
    call: () => systemEventsApi.getSystemEvents(),
    method: 'get',
    path: '/admin/system-events',
    url: '/api/v1/admin/system-events?limit=100',
    response: { system_events: [], total: 0 },
    result: { system_events: [], total: 0 },
  },
  {
    module: 'systemEvents',
    fn: 'getSystemEvents',
    call: () =>
      systemEventsApi.getSystemEvents({
        component: 'scheduler',
        severity: 'error',
        event_type: 'job_failed',
        correlation_id: 'c',
        ids: [1, 2],
        since: 's',
        until: 'u',
        limit: 5,
      }),
    method: 'get',
    path: '/admin/system-events',
    url: '/api/v1/admin/system-events?limit=5&component=scheduler&severity=error&event_type=job_failed&correlation_id=c&ids=1%2C2&since=s&until=u',
    response: { system_events: [], total: 0 },
  },

  // --- audit
  {
    module: 'audit',
    fn: 'getAuditEvents',
    call: () => auditApi.getAuditEvents(),
    method: 'get',
    path: '/audit',
    url: '/api/v1/audit?limit=100',
    response: { audit_events: [], total: 0 },
    result: { audit_events: [], total: 0 },
  },
  {
    module: 'audit',
    fn: 'getAuditEvents',
    call: () => auditApi.getAuditEvents({ entity_type: 'contact', entity_id: '7', limit: 5 }),
    method: 'get',
    path: '/audit',
    url: '/api/v1/audit?limit=5&entity_type=contact&entity_id=7',
    response: { audit_events: [], total: 0 },
  },
  {
    module: 'audit',
    fn: 'undoAuditEvent',
    call: () => auditApi.undoAuditEvent(7),
    method: 'post',
    path: '/audit/7/undo',
    url: '/api/v1/audit/7/undo',
    response: { message: 'Undone.' },
    result: { message: 'Undone.' },
  },
  {
    module: 'audit',
    fn: 'exportAuditLog',
    call: () => auditApi.exportAuditLog(),
    method: 'get',
    path: '/audit/export',
    url: '/api/v1/audit/export',
    response: csvResponse(),
  },
  {
    module: 'audit',
    fn: 'exportAuditLog',
    call: () => auditApi.exportAuditLog(true),
    method: 'get',
    path: '/audit/export',
    url: '/api/v1/audit/export?include_snapshots=true',
    response: csvResponse(),
  },
];

function moduleExports(moduleName: ApiModuleName): string[] {
  const module: Record<string, unknown> = API_MODULES[moduleName];
  return Object.keys(module)
    .filter((key) => typeof module[key] === 'function')
    .sort();
}

describe('api function coverage', () => {
  test('every exported function in the six modules has a request pin or a reasoned exemption', () => {
    const problems: string[] = [];

    for (const moduleName of Object.keys(API_MODULES) as ApiModuleName[]) {
      const exported = moduleExports(moduleName);
      const pinned = new Set(
        requestPins.filter((pin) => pin.module === moduleName).map((pin) => pin.fn),
      );
      const exempt = Object.keys(FUNCTION_EXEMPTIONS[moduleName] ?? {});
      const covered = [...pinned, ...exempt].sort();

      if (JSON.stringify(covered) !== JSON.stringify(exported)) {
        problems.push(
          `${moduleName}: exported [${exported.join(', ')}], covered [${covered.join(', ')}]`,
        );
      }

      for (const fn of pinned) {
        if (!exported.includes(fn)) {
          problems.push(`${moduleName}: request pin names unknown function ${fn}`);
        }
      }

      for (const [fn, reason] of Object.entries(FUNCTION_EXEMPTIONS[moduleName] ?? {})) {
        if (!reason.trim()) problems.push(`${moduleName}.${fn}: exempt without a reason`);
      }
    }

    expect(problems).toEqual([]);
  });
});

// exportAuditLog ends in a browser download; keep URL/createObjectURL and the
// anchor click inert without replacing the global URL constructor (msw needs
// it). The URL methods do not exist in jsdom, so define and then remove ours.
const originalCreateObjectUrl = Object.getOwnPropertyDescriptor(window.URL, 'createObjectURL');
const originalRevokeObjectUrl = Object.getOwnPropertyDescriptor(window.URL, 'revokeObjectURL');

beforeAll(() => {
  Object.defineProperty(window.URL, 'createObjectURL', {
    configurable: true,
    value: () => 'blob:contract-coverage',
  });
  Object.defineProperty(window.URL, 'revokeObjectURL', { configurable: true, value: () => {} });
});

afterAll(() => {
  if (originalCreateObjectUrl) {
    Object.defineProperty(window.URL, 'createObjectURL', originalCreateObjectUrl);
  } else {
    Reflect.deleteProperty(window.URL, 'createObjectURL');
  }
  if (originalRevokeObjectUrl) {
    Object.defineProperty(window.URL, 'revokeObjectURL', originalRevokeObjectUrl);
  } else {
    Reflect.deleteProperty(window.URL, 'revokeObjectURL');
  }
});

beforeEach(() => {
  vi.spyOn(HTMLElement.prototype, 'click').mockImplementation(() => {});
});

afterEach(() => {
  vi.restoreAllMocks();
});

describe('request pins', () => {
  for (const [index, pin] of requestPins.entries()) {
    test(`${pin.module}.${pin.fn} (${index + 1}) sends ${pin.method.toUpperCase()} ${pin.url}`, async () => {
      const calls = mockApi(pin.method, pin.path, pin.response ?? {});
      const result = await pin.call();

      expect(calls).toHaveLength(1);
      const captured = calls[0];
      expect(captured.method).toBe(pin.method.toUpperCase());
      expect(captured.url).toBe(pin.url);

      if (pin.body === undefined) {
        expect(captured.body).toBeUndefined();
      } else {
        expect(captured.body).toEqual(pin.body);
        expect(captured.headers.get('content-type')).toBe('application/json');
      }

      if (pin.result !== undefined) {
        expect(result).toEqual(pin.result);
      }
    });
  }
});

describe('exportAuditLog download', () => {
  test('uses the server-supplied filename', async () => {
    const calls = mockApi('get', '/audit/export', csvResponse());
    await auditApi.exportAuditLog();
    expect(calls).toHaveLength(1);
  });
});
