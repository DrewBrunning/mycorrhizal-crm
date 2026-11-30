import { afterEach, describe, expect, test } from 'vitest';
import { ariaReferenceViolations } from './a11y';

afterEach(() => {
  document.body.innerHTML = '';
});

function mount(html: string) {
  document.body.innerHTML = html;
}

describe('ariaReferenceViolations', () => {
  test('accepts a fully resolved fragment', () => {
    mount(`
      <label for="name">Name</label>
      <input id="name" aria-describedby="hint" />
      <p id="hint">Your full name</p>
      <button aria-controls="panel" aria-expanded="false">Toggle</button>
      <div id="panel" hidden></div>
    `);
    expect(ariaReferenceViolations()).toEqual([]);
  });

  test('reports duplicate ids', () => {
    mount('<div id="row"></div><div id="row"></div>');
    expect(ariaReferenceViolations()).toEqual([
      'duplicate id "row" on <div id="row">, <div id="row">',
    ]);
  });

  test('reports a missing aria reference target', () => {
    mount('<input aria-labelledby="gone" />');
    expect(ariaReferenceViolations()).toEqual([
      '<input> aria-labelledby="gone" points at missing #gone',
    ]);
  });

  test('reports a missing label target', () => {
    mount('<label for="gone">Name</label>');
    expect(ariaReferenceViolations()).toEqual(['<label for="gone"> points at missing #gone']);
  });
});
