import { expect } from 'vitest';

/**
 * Web twin of the Android `assertAccessibleSemantics` tree walk, for the
 * reference-integrity half axe only checks on rendered routes.
 *
 * Catches:
 *  - duplicate ids (two mounted components reusing a static id),
 *  - `aria-labelledby|describedby|controls|owns|activedescendant|flowto|
 *    errormessage|details` tokens with no matching element,
 *  - `label[for]` with no matching element.
 *
 * Run against `document.body` after render so portal content (MUI dialogs,
 * menus, popovers) is included.
 */
const REFERENCE_ATTRIBUTES = [
  'aria-labelledby',
  'aria-describedby',
  'aria-controls',
  'aria-owns',
  'aria-activedescendant',
  'aria-flowto',
  'aria-errormessage',
  'aria-details',
] as const;

export function ariaReferenceViolations(root: ParentNode = document.body): string[] {
  const doc = root.ownerDocument ?? (root as Document);
  const violations: string[] = [];

  const byId = new Map<string, Element[]>();
  for (const el of Array.from(doc.querySelectorAll('[id]'))) {
    const id = el.getAttribute('id');
    if (!id) continue;
    const seen = byId.get(id);
    if (seen) seen.push(el);
    else byId.set(id, [el]);
  }
  for (const [id, els] of byId) {
    if (els.length > 1) violations.push(`duplicate id "${id}" on ${describeElements(els)}`);
  }

  for (const el of Array.from(
    doc.querySelectorAll(REFERENCE_ATTRIBUTES.map((a) => `[${a}]`).join(',')),
  )) {
    for (const attr of REFERENCE_ATTRIBUTES) {
      const value = el.getAttribute(attr);
      if (!value) continue;
      for (const id of value.split(/\s+/).filter(Boolean)) {
        if (!byId.has(id)) {
          violations.push(`${describeElement(el)} ${attr}="${value}" points at missing #${id}`);
        }
      }
    }
  }

  for (const label of Array.from(doc.querySelectorAll('label[for]'))) {
    const target = label.getAttribute('for');
    if (target && !byId.has(target)) {
      violations.push(`<label for="${target}"> points at missing #${target}`);
    }
  }

  return violations;
}

export function expectValidAriaReferences(root: ParentNode = document.body): void {
  const violations = ariaReferenceViolations(root);
  expect(violations, violations.join('\n')).toEqual([]);
}

function describeElement(el: Element): string {
  const id = el.getAttribute('id');
  const tag = el.tagName.toLowerCase();
  return id ? `<${tag} id="${id}">` : `<${tag}>`;
}

function describeElements(els: Element[]): string {
  return els.map(describeElement).join(', ');
}
