// Rendered text contrast for form inputs (#3102), plus the colour maths the
// non-text contrast gallery spec (#3096) shares.
//
// axe's `color-contrast` rule returns form inputs as `incomplete` (needs
// review) and never checks placeholders, while the suite's gates fail only on
// `violations`. So typed text and placeholders were never contrast-checked:
// the top-bar search field's 3.79:1 on Graphite (#3097) passed every scan.
//
// The browser side only *reads* computed styles (colour strings plus the
// ancestor background stack); every number is computed here in Node by the
// pure functions below, which inputContrast.vitest.ts unit-tests. Kept free of
// Playwright runtime imports so vitest can load it.
import type { Page } from '@playwright/test';

export interface Rgba {
  r: number;
  g: number;
  b: number;
  /** 0..1 */
  a: number;
}

const WHITE: Rgba = { r: 255, g: 255, b: 255, a: 1 };

/**
 * Parses a CSS colour as `getComputedStyle` reports it (`rgb()`/`rgba()`, in
 * either the legacy comma or the modern space syntax) or a `#rgb`/`#rrggbb`
 * hex (theme tokens). Anything else is a programming error, not a pass.
 */
export function parseCssColor(input: string): Rgba {
  const s = input.trim().toLowerCase();
  if (s === 'transparent') return { r: 0, g: 0, b: 0, a: 0 };
  const hex = /^#([0-9a-f]{3}|[0-9a-f]{6})$/.exec(s);
  if (hex) {
    const h =
      hex[1].length === 3
        ? hex[1]
            .split('')
            .map((c) => c + c)
            .join('')
        : hex[1];
    const n = Number.parseInt(h, 16);
    return { r: (n >> 16) & 255, g: (n >> 8) & 255, b: n & 255, a: 1 };
  }
  const fn = /^rgba?\((.*)\)$/.exec(s);
  if (fn) {
    const parts = fn[1]
      .replace('/', ' ')
      .split(/[\s,]+/)
      .filter(Boolean);
    if (parts.length === 3 || parts.length === 4) {
      const [r, g, b] = parts.slice(0, 3).map(Number);
      const rawA = parts[3];
      const a =
        rawA === undefined
          ? 1
          : rawA.endsWith('%')
            ? Number(rawA.slice(0, -1)) / 100
            : Number(rawA);
      if ([r, g, b, a].every((v) => Number.isFinite(v))) return { r, g, b, a };
    }
  }
  throw new Error(`inputContrast: cannot parse CSS colour ${JSON.stringify(input)}`);
}

/** Source-over: `top` painted on an opaque `bottom`. */
export function blend(top: Rgba, bottom: Rgba): Rgba {
  const a = top.a;
  return {
    r: top.r * a + bottom.r * (1 - a),
    g: top.g * a + bottom.g * (1 - a),
    b: top.b * a + bottom.b * (1 - a),
    a: 1,
  };
}

/**
 * The opaque colour behind an element: `layers` are the `background-color`s of
 * the element and its ancestors, nearest first. Stops at the first opaque
 * layer; white (the canvas) if none is opaque.
 */
export function compositeBackground(layers: readonly string[]): Rgba {
  const parsed: Rgba[] = [];
  for (const layer of layers) {
    const c = parseCssColor(layer);
    parsed.push(c);
    if (c.a >= 1) break;
  }
  const last = parsed.at(-1);
  let base = WHITE;
  if (last && last.a >= 1) {
    parsed.pop();
    base = last;
  }
  for (let i = parsed.length - 1; i >= 0; i--) base = blend(parsed[i], base);
  return base;
}

const channel = (c: number): number => {
  const v = c / 255;
  return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
};

/** WCAG 2.x relative luminance of an opaque colour. */
export function relativeLuminance(c: Rgba): number {
  return 0.2126 * channel(c.r) + 0.7152 * channel(c.g) + 0.0722 * channel(c.b);
}

/** WCAG 2.x contrast ratio of two opaque colours. */
export function contrastRatio(a: Rgba, b: Rgba): number {
  const la = relativeLuminance(a);
  const lb = relativeLuminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/**
 * Contrast of a (possibly translucent) foreground over its background stack.
 * `opacity` is the foreground's own `opacity` (e.g. MUI's placeholder 0.42),
 * folded into its alpha because the browser paints it that way.
 */
export function foregroundContrast(
  foreground: string,
  backgroundLayers: readonly string[],
  opacity = 1,
): number {
  const bg = compositeBackground(backgroundLayers);
  const fg = parseCssColor(foreground);
  return contrastRatio(blend({ ...fg, a: fg.a * opacity }, bg), bg);
}

/** What the page reports for one input; numbers are computed in Node. */
export interface RawInputSample {
  selector: string;
  kind: 'value' | 'placeholder';
  color: string;
  opacity: number;
  backgroundLayers: string[];
}

export interface InputContrastEntry {
  selector: string;
  kind: 'value' | 'placeholder';
  ratio: number;
}

export function toEntries(samples: readonly RawInputSample[]): InputContrastEntry[] {
  return samples.map((s) => ({
    selector: s.selector,
    kind: s.kind,
    ratio: Math.round(foregroundContrast(s.color, s.backgroundLayers, s.opacity) * 100) / 100,
  }));
}

/** WCAG 1.4.3 AA floor for typed text and placeholders. */
export const INPUT_TEXT_MIN_RATIO = 4.5;

export function inputContrastFailures(
  entries: readonly InputContrastEntry[],
  min = INPUT_TEXT_MIN_RATIO,
): InputContrastEntry[] {
  return entries.filter((e) => e.ratio < min);
}

const TEXT_INPUT_TYPES = ['text', 'search', 'email', 'tel', 'url', 'number', 'password'];

/**
 * Reads every visible, enabled text `input` and `textarea` (inside `context`,
 * a CSS selector, when given): its typed value's `color` when it has a value,
 * else its `::placeholder` colour and opacity. A placeholder MUI hides (opacity
 * 0 while a floating label sits over it) is not painted and is not measured.
 * Disabled controls are exempt (WCAG 1.4.3 "inactive user interface component").
 */
export async function measureInputTextContrast(
  page: Page,
  context?: string,
): Promise<InputContrastEntry[]> {
  const samples = await page.evaluate(
    ({ types, scope }) => {
      const roots = scope ? Array.from(document.querySelectorAll(scope)) : [document.body];
      const els = roots.flatMap((root) =>
        Array.from(
          root.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>('input, textarea'),
        ),
      );
      const out: Array<{
        selector: string;
        kind: 'value' | 'placeholder';
        color: string;
        opacity: number;
        backgroundLayers: string[];
      }> = [];
      const describe = (el: Element): string => {
        const tag = el.tagName.toLowerCase();
        for (const attr of ['aria-label', 'name', 'id', 'placeholder']) {
          const v = el.getAttribute(attr);
          if (v) return `${tag}[${attr}="${v}"]`;
        }
        return tag;
      };
      for (const el of new Set(els)) {
        if (el instanceof HTMLInputElement && !types.includes(el.type)) continue;
        if (el.disabled) continue;
        const style = getComputedStyle(el);
        const rect = el.getBoundingClientRect();
        if (rect.width === 0 || rect.height === 0) continue;
        if (style.visibility !== 'visible' || style.display === 'none') continue;
        let opacityChain = 1;
        const backgroundLayers: string[] = [];
        for (let n: Element | null = el; n; n = n.parentElement) {
          const s = getComputedStyle(n);
          opacityChain *= Number(s.opacity);
          backgroundLayers.push(s.backgroundColor);
        }
        if (opacityChain === 0) continue;
        if (el.value !== '') {
          out.push({
            selector: describe(el),
            kind: 'value',
            color: style.color,
            opacity: 1,
            backgroundLayers,
          });
        } else if (el.placeholder) {
          const ph = getComputedStyle(el, '::placeholder');
          const opacity = Number(ph.opacity);
          if (opacity === 0) continue;
          out.push({
            selector: describe(el),
            kind: 'placeholder',
            color: ph.color,
            opacity,
            backgroundLayers,
          });
        }
      }
      return out;
    },
    { types: TEXT_INPUT_TYPES, scope: context ?? null },
  );
  return toEntries(samples);
}
