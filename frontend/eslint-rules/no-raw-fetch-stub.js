// local/no-raw-fetch-stub (issue #3511, parent #3466 item 4).
//
// A test that replaces the global `fetch` with a hand-built object only proves
// the shape that test author remembered: no status, no headers, no URL
// matching, so a drifting path/query/body keeps passing. `src/api/*.test.ts`
// runs requests through msw instead (src/test/mswServer.ts), where the handler
// sees (and can reject) the real request.
//
// The rule is scoped to `src/api/*.test.ts` by eslint.config.js; files that
// still carry a raw stub are listed in eslint-rules/raw-fetch-stub-allowlist.json
// and that list only shrinks as the parent issue migrates them.

const MESSAGE_ID = 'rawFetchStub';

const GLOBALS = new Set(['globalThis', 'window', 'global', 'self']);

/** A string literal or no-substitution template with the given text. */
function stringValue(node) {
  if (!node) return undefined;
  if (node.type === 'Literal' && typeof node.value === 'string') return node.value;
  if (node.type === 'TemplateLiteral' && node.expressions.length === 0) {
    return node.quasis[0].value.cooked;
  }
  return undefined;
}

function isGlobalObject(node) {
  return node?.type === 'Identifier' && GLOBALS.has(node.name);
}

/** `vi.stubGlobal('fetch', ...)` */
function isStubGlobalFetch(callee) {
  if (callee.type !== 'MemberExpression' || callee.computed) return false;
  if (callee.object.type !== 'Identifier' || callee.object.name !== 'vi') return false;
  if (callee.property.type !== 'Identifier' || callee.property.name !== 'stubGlobal') return false;
  return true;
}

/** `vi.spyOn(globalThis | window | global | self, 'fetch')` */
function isSpyOnFetch(callee) {
  if (callee.type !== 'MemberExpression' || callee.computed) return false;
  if (callee.object.type !== 'Identifier' || callee.object.name !== 'vi') return false;
  if (callee.property.type !== 'Identifier' || callee.property.name !== 'spyOn') return false;
  return true;
}

/** `globalThis.fetch = ...` */
function isFetchAssignment(left) {
  if (left.type !== 'MemberExpression' || left.computed) return false;
  if (!isGlobalObject(left.object)) return false;
  return left.property.type === 'Identifier' && left.property.name === 'fetch';
}

export default {
  meta: {
    type: 'problem',
    docs: {
      description: 'Disallow raw fetch stubs in src/api tests; use the msw harness (#3511).',
    },
    messages: {
      rawFetchStub:
        'Do not stub global fetch: use mockApi() from src/test/mswServer.ts so the real request (method, URL, body) is asserted (#3511).',
    },
    schema: [],
  },
  create(context) {
    function reportStubGlobal(node) {
      const [name] = node.arguments;
      if (stringValue(name) !== 'fetch') return;
      context.report({ node, messageId: MESSAGE_ID });
    }

    function reportSpyOn(node) {
      const [target, name] = node.arguments;
      if (!isGlobalObject(target) || stringValue(name) !== 'fetch') return;
      context.report({ node, messageId: MESSAGE_ID });
    }

    return {
      CallExpression(node) {
        if (node.callee.type !== 'MemberExpression') return;
        if (isStubGlobalFetch(node.callee)) reportStubGlobal(node);
        if (isSpyOnFetch(node.callee)) reportSpyOn(node);
      },
      AssignmentExpression(node) {
        if (node.operator !== '=') return;
        if (isFetchAssignment(node.left)) context.report({ node, messageId: MESSAGE_ID });
      },
    };
  },
};
