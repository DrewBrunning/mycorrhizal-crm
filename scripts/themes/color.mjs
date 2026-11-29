// Colour math for the theme tooling (no dependencies).
// hex <-> sRGB <-> linear sRGB <-> OKLab/OKLCH, WCAG contrast, gamut mapping.

export function hexToRgb(hex) {
  const m = /^#([0-9a-fA-F]{6})$/.exec(hex);
  if (!m) throw new Error(`invalid hex colour: ${hex}`);
  const n = parseInt(m[1], 16);
  return [(n >> 16) & 255, (n >> 8) & 255, n & 255];
}

export function rgbToHex(rgb) {
  return (
    '#' +
    rgb
      .map((v) => Math.max(0, Math.min(255, Math.round(v))).toString(16).padStart(2, '0'))
      .join('')
      .toUpperCase()
  );
}

const toLinear = (c) => {
  const v = c / 255;
  return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
};
const fromLinear = (v) => {
  const c = v <= 0.0031308 ? 12.92 * v : 1.055 * Math.abs(v) ** (1 / 2.4) - 0.055;
  return c * 255;
};

export const hexToLinear = (hex) => hexToRgb(hex).map(toLinear);
export const linearToHex = (lin) => rgbToHex(lin.map(fromLinear));

export function linearToOklab([r, g, b]) {
  const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
  const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
  const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
  return [
    0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
    1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
    0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s,
  ];
}

export function oklabToLinear([L, a, b]) {
  const l = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3;
  const m = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3;
  const s = (L - 0.0894841775 * a - 1.291485548 * b) ** 3;
  return [
    4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
    -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
    -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s,
  ];
}

export const hexToOklab = (hex) => linearToOklab(hexToLinear(hex));

export function oklabToOklch([L, a, b]) {
  const c = Math.hypot(a, b);
  let h = (Math.atan2(b, a) * 180) / Math.PI;
  if (h < 0) h += 360;
  return { l: L, c, h: c < 1e-4 ? 0 : h };
}

export function oklchToOklab({ l, c, h }) {
  const r = (h * Math.PI) / 180;
  return [l, c * Math.cos(r), c * Math.sin(r)];
}

const EPS = 1e-6;
const inGamut = (lin) => lin.every((v) => v >= -EPS && v <= 1 + EPS);

/** OKLab -> hex, reducing chroma (never lightness) until the colour is inside sRGB. */
export function oklabToHex(lab) {
  const [L, a, b] = lab;
  const Lc = Math.max(0, Math.min(1, L));
  let lin = oklabToLinear([Lc, a, b]);
  if (!inGamut(lin)) {
    let lo = 0;
    let hi = 1;
    for (let i = 0; i < 24; i++) {
      const mid = (lo + hi) / 2;
      if (inGamut(oklabToLinear([Lc, a * mid, b * mid]))) lo = mid;
      else hi = mid;
    }
    lin = oklabToLinear([Lc, a * lo, b * lo]);
  }
  return linearToHex(lin.map((v) => Math.max(0, Math.min(1, v))));
}

export const oklchToHex = (lch) => oklabToHex(oklchToOklab(lch));

const round = (v, d) => Number(v.toFixed(d));

/** { oklch: {l,c,h}, hex } for a hex colour — hex is authoritative. */
export function colorFromHex(hex) {
  const H = hex.toUpperCase();
  const { l, c, h } = oklabToOklch(hexToOklab(H));
  return { oklch: { l: round(l, 4), c: round(c, 4), h: round(h, 1) }, hex: H };
}

/** Shift OKLab lightness of a hex colour by delta (chroma/hue kept, gamut-mapped). */
export function shiftLightness(hex, delta) {
  const [L, a, b] = hexToOklab(hex);
  return oklabToHex([L + delta, a, b]);
}

export function luminance(hex) {
  const [r, g, b] = hexToLinear(hex);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

export function contrast(a, b) {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/** fg at `alpha` composited over bg in gamma-encoded sRGB (what a browser does). */
export function composite(fg, bg, alpha) {
  const f = hexToRgb(fg);
  const g = hexToRgb(bg);
  return rgbToHex(f.map((v, i) => v * alpha + g[i] * (1 - alpha)));
}

export function oklabDistance(a, b) {
  const x = hexToOklab(a);
  const y = hexToOklab(b);
  return Math.hypot(x[0] - y[0], x[1] - y[1], x[2] - y[2]);
}

export const MACHADO = {
  protanopia: [
    [0.152286, 1.052583, -0.204868],
    [0.114503, 0.786281, 0.099216],
    [-0.003882, -0.048116, 1.051998],
  ],
  deuteranopia: [
    [0.367322, 0.860646, -0.227968],
    [0.280085, 0.672501, 0.047413],
    [-0.01182, 0.04294, 0.968881],
  ],
  tritanopia: [
    [1.255528, -0.076749, -0.178779],
    [-0.078411, 0.930809, 0.147602],
    [0.004733, 0.691367, 0.3039],
  ],
};

/** Simulate a vision deficiency; returns OKLab. Monochromacy = luminance as gray. */
export function simulateVision(hex, vision) {
  if (vision === 'monochromacy') {
    const y = luminance(hex);
    return linearToOklab([y, y, y]);
  }
  const m = MACHADO[vision];
  const lin = hexToLinear(hex);
  const out = m.map((row) => Math.max(0, Math.min(1, row[0] * lin[0] + row[1] * lin[1] + row[2] * lin[2])));
  return linearToOklab(out);
}
