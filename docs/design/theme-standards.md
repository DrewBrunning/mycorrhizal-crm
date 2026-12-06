---
title: Theme standards
parent: Development
nav_order: 30
---

# Theme standards

A theme is one file, `assets/themes/<id>.json`, validated against `assets/themes/theme.schema.json`.
It carries **colour only** — no platform names, no per-platform overrides. The checker
(`scripts/themes/standard.mjs`) is the executable form of this page; if they disagree, fix the one
that is wrong in the same change.

## File format

```json
{ "id": "mycorrhizal", "label": "Mycorrhizal", "group": "everyday", "sortOrder": 10,
  "tier": "standard", "vision": "protanopia", "borderWidth": 1, "focusRingWidth": 2,
  "light": { "...roles": "..." }, "dark": { "...roles": "..." } }
```

- `id` is kebab-case and equals the file name. `group` is `everyday|seasonal|accessibility`.
  `tier` is the theme's conformance claim and selects the column in the standard below:
  `standard` claims WCAG AA (with 7:1 primary text), `high-contrast` claims AAA and beyond, and
  `low-contrast` claims neither (a bounded 3–6:1 band). `aaaBrandSurface` (optional) additionally
  claims the AppBar brand pair is AAA. `vision` (optional) is
  `protanopia|deuteranopia|tritanopia|monochromacy`.
- **Both modes are mandatory.** Each role value is `{ "hex": "#RRGGBB", "oklch": {l,c,h} }`; the hex is
  authoritative for contrast maths and `oklch` must agree with it (tolerance 0.02 in OKLab).
- Roles: `primary`, `secondary`, `success`, `warning`, `error`, `info` (each `main`, `dark`,
  `contrastText`), `background.default|paper`, `surface.default|raised|sunken`,
  `text.primary|secondary|onBrand|onBrandMuted`, `border.subtle|strong`, `action.selected|hover`,
  `focus.ring`, `divider`.
- `avatar` is an optional array of exactly **eight** `{ main, contrastText }` fills used for
  photo-less contact avatars. Omit it and the generator derives a palette from the theme's primary
  hue; every shipped theme defines its own so that Mycorrhizal, Inkcap and Cornflower do not
  share the same avatars. The palette is chosen by a stable contact seed, not at random.

## Derived roles

A theme file may omit the derivable roles; `scripts/themes/derive.mjs` fills them (an explicit value
always wins, so derive is idempotent):

| Role | Rule |
|---|---|
| `*.dark` (hover/pressed) | `main` with OKLab L moved 0.05 **away from** `*.contrastText` (darker under a light label, lighter under a dark label), so the label keeps its contrast in the interaction state |
| `surface.sunken` | `background.default` with OKLab L −0.025 (light) / −0.03 (dark), then stepped back toward `background.default` in 0.005 OKLab-L steps until every ground rule below passes (minimum and maximum bounds), because inset wells paint it (#3099) |
| `action.selected`, `action.hover` | Opaque colours for selected and hovered rows (#3100). Searched in OKLCH at `primary.main`'s hue, chroma 0–0.06 and lightness within ±0.10 of the mean OKLab L of the three page grounds, both in 0.002 steps. Candidates must pass every ground rule except `border.strong`. In dark modes both colours must also be lighter (higher OKLab L) than the lightest of the three grounds, because a darker-than-page highlight reads as a hole; in light modes either side is allowed, but `hover` stays on the same side of the grounds as `selected`. `selected` is the candidate with the largest minimum OKLab distance to the three grounds; `hover` is the candidate whose minimum distance is closest to half of that (at least 0.01, and at least 0.01 from `selected`). Deterministic; an explicit value is kept |
| `border.subtle` | `background.paper` with L −0.08 (light) / +0.10 (dark), stepped 0.01 until it reaches the tier's floor against `background.paper` (1.2:1; 4.5:1 for `high-contrast`) |
| `focus.ring` | `primary.main`; falls back to `border.strong` if it is under the tier's focus floor on either background |
| `text.onBrand` | `primary.contrastText` |
| `text.onBrandMuted` | `text.onBrand` at 70% over `primary.main`, alpha raised 5% at a time until 4.5:1 (7:1 `high-contrast`, 3:1 `low-contrast`) |
| `avatar[0..7]` | Eight fills from the primary hue, rotated by 0, ±28, ±58, ±118 and 180 degrees; each fill picks black, white or `text.primary` for its label and nudges lightness until it clears the tier's text floor |

## The standard

Contrast ratios are computed from the hex values (WCAG relative luminance). Text, status colours used as
text, every fill colour used as a meaningful non-text element, and the focus ring are checked against
**all four** grounds the app paints: `background.default` (the page), `background.paper` (cards),
`surface.raised` (dialogs, menus, popovers) and `surface.sunken` (inset wells, `<Surface variant="inset">`).

`action.selected` and `action.hover` are grounds too: the opaque colours behind selected and hovered
rows. Every rule above holds on them except `border.strong`, because outlined fields do not sit inside
selected rows. `border.strong` is excluded for a reason: a form-control border needs 3:1 only against the
colour just outside it, and selected and hover colours fill selectable rows. A selectable row never
contains an outlined input (an interactive control nested inside an interactive row breaks tap
handling on mobile), so no `border.strong` outline is ever drawn on `action.selected` or
`action.hover`. They must also stay visibly apart, measured as OKLab distance: `action.selected` at
least 0.020 from each of `background.default|paper` and `surface.raised`, `action.hover` at least
0.010 from each, and `action.selected` at least 0.010 from `action.hover`. Selection is never colour
alone (WCAG 1.4.1): selected rows also carry a 3px inline-start bar in `primary.main` (selected
toggle buttons a 2px bottom border).

Elevation on the web is read by lightness, not by shadow: `background.default` is the page canvas,
`background.paper`/`surface.raised` are the raised surfaces (sidebar, cards, panels, dialogs), and
`surface.sunken` is an inset well. A theme may make the raised surface darker than the canvas in
dark mode; in light mode, Mycorrhizal deliberately uses a darker canvas and cream raised surfaces
instead of white cards. The theme gallery's axe sweep found a theme whose primary
failed on `surface.raised`, which the earlier two-ground rule missed.

`primary` and the status roles (`success`, `warning`, `error`, `info`) are **text roles**: they are
drawn as glyphs and held to the text floor. `secondary` is a **fill/non-text role** in this app: it is
used for chart marks, switch tracks, timeline dots and filled controls, never as small text. Every fill
role – including secondary – is still held to the WCAG 1.4.11 non-text floor wherever it is a meaningful
icon, mark or control, because the gallery's graph and switches use all six.

| Rule | `standard` | `high-contrast` | `low-contrast` |
|---|---|---|---|
| `text.primary` | ≥ 7:1 | 10:1 – 15:1 | 3:1 – 6:1 |
| `text.secondary` | ≥ 4.5:1 | ≥ 7:1 | 3:1 – 6:1 |
| text-role `main` used as text | ≥ 4.5:1 | ≥ 7:1 | 3:1 – 6:1 |
| text-role `dark` used as text (hover shades) | ≥ 4.5:1 | ≥ 7:1 | ≥ 3:1 |
| every `*.main` used as a non-text element (icons, chart marks, switch tracks) | ≥ 3:1 | ≥ 4.5:1 | ≥ 3:1 |
| every `contrastText` on its own `main` **and** `dark` | ≥ 4.5:1 | ≥ 7:1 | ≥ 3:1 |
| every `avatar[i].contrastText` on `avatar[i].main` | ≥ 4.5:1 | ≥ 7:1 | ≥ 3:1 |
| `focus.ring` | ≥ 3:1 | ≥ 4.5:1 | ≥ 3:1 |
| `border.strong` (form controls) vs every ground | ≥ 3:1 | ≥ 4.5:1 | ≥ 3:1 |
| `border.subtle` (decorative) vs `background.paper` | ≥ 1.2:1 | ≥ 4.5:1 | ≥ 1.2:1 |
| `borderWidth` / `focusRingWidth` | default 1 / 2 | ≥ 2 / ≥ 3 | default |

`divider` and `border.subtle` are decorative separators (WCAG 1.4.11 exempt), so they are not held to
3:1. The checker still holds `text.onBrand` to the `contrastText` row and `text.onBrandMuted` to the
tier's muted floor, both on `primary.main`.

The app-wide conformance claim is WCAG 2.2 AA. `low-contrast` knowingly fails WCAG AA contrast, but it is a conforming alternate version, not an exception to that claim: every other theme meets 1.4.3 and 1.4.11, and Lichen is reachable only from the settings UI. It is an opt-in accommodation, never auto-selected; its
picker description states the trade-off; axe `color-contrast` is skipped for this tier only; the
[accessibility statement](../accessibility.html) says so. The upper bounds in its column are part of the rule, so the tier
cannot drift into a high-contrast palette.

`tier` is the per-theme conformance claim, not an assumption about the theme's group: a new
seasonal theme is `standard` and must pass AA, and a theme that declares neither is tested to the
`low-contrast` bounds. The AA axe scans follow `tier` (skipping `color-contrast` only for
`low-contrast`), and the AAA brand-surface scan follows the separate `aaaBrandSurface` claim.

### Brand-surface AAA claim

A theme may set `aaaBrandSurface: true` when its AppBar pair — the light-mode
`primary.contrastText` on `primary.main`, which the AppBar keeps in both modes — meets 7:1. The
checker enforces the claim on the theme that makes it. The rendered AAA scan covers only themes
that declare it; a standard-tier theme that does not claim it is covered by the AA gate and the
tier rules above, never by the AAA rule. This is why a theme can be AA for its palette while its
brand bar is AAA (mycorrhizal), and why a high-contrast theme may still decline the narrower
claim.

### Colour-vision rules

When a theme declares `vision`, simulate each of `success.main`, `warning.main`, `error.main`,
`info.main` and `primary.main` with the Machado 2009 severity-1.0 matrices on linear sRGB
(`scripts/themes/color.mjs`, `MACHADO`); monochromacy is the colour's relative luminance as gray.
Then in OKLab:

- every pair of the four status colours must be at least **0.10** apart
  (`VISION_MIN_DELTA`); for monochromacy at least **0.08** apart in L
  (`MONOCHROMACY_MIN_DELTA_L`);
- for the three chromatic visions, `primary.main` must also be at least 0.10 from each status colour.

Themes without `vision` get the same report as non-failing advisories. Status meaning is never
carried by colour alone (icon plus text).

## How a theme is verified

1. **The checker** proves the colour values meet the tier: `node scripts/themes/standard.mjs assets/themes/*.json`
   and `node --test 'scripts/themes/*.test.mjs'`, run in the `Frontend (Vitest)` job.
2. **The internal theme gallery** (#3055) is where a theme is inspected visually at design time and
   scanned with axe on every PR.
3. **The release / dry-run battery** runs the real main flows (the accessibility spec) under every
   theme × mode with `A11Y_ALL_THEMES=1`.

## Adding a theme

Add `assets/themes/<id>.json` with the key roles, run the checker, then regenerate both targets:

```bash
node scripts/themes/standard.mjs assets/themes/*.json
node scripts/themes/generate.mjs --target web
node scripts/themes/generate.mjs --target android
```

No code edits are needed: the web registry and the Android `GeneratedThemes` map are built from the
generated artifacts (`scripts/themes/generate.test.mjs` proves a fixture theme flows through).
