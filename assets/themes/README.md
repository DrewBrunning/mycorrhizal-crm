# Themes

Canonical, platform-agnostic theme files — `assets/themes/<id>.json`, validated by
`theme.schema.json` and `scripts/themes/standard.mjs`, and turned into web and Android code by
`scripts/themes/generate.mjs`. The standard every theme must meet is `docs/design/theme-standards.md`.

> **History.** This README was `assets/colors/README.md`, describing the single palette that is now
> `mycorrhizal.json` (the former `assets/colors/tokens.json`). The sections below document that
> palette's provenance and derivation; the file format and the contrast rules have moved to the
> standards doc. In the old file the status colours are named `russula`/`chanterelle`/`laccaria`/`moss`
> and the surfaces `bone`/`parchment`/`paper`; in the theme file they are the roles `error`/`warning`/
> `info`/`success` and `background.default`/`background.paper`+`surface.default`/`surface.raised`.
> `hypha` is `divider` (and `border.strong` is its stronger variant).

**Regenerate** after editing any theme file:

```bash
node scripts/themes/generate.mjs --target web
node scripts/themes/generate.mjs --target android
```

## Naming

Every theme has a `label` (its name) and a `description` (one line shown under the name in the picker).

- **Names are proper names, in Title Case,** drawn from the forest floor: fungi, wildflowers, lichen.
  They are evocative, not descriptive; the swatches and the description carry the meaning.
- **Descriptions are one sentence-case sentence.** Everyday themes describe how they look ("Crisp blue
  on cool white."). Accessibility themes say what they are for ("Red-green safe, for deuteranopia and
  deuteranomaly."); the medical term belongs in the description, not the name.
- **Keys (`id`, the file name):** everyday themes are keyed by their name (`cornflower`, `inkcap`).
  Accessibility themes keep a key that says what they are for (`deuteranopia`, `high-contrast`), so
  the file to edit is easy to find.
- Translations use each language's own common name for the species (Latin names are noted beside the
  English Android strings) and its own capitalisation rules.

`scripts/themes/names.test.mjs` pins the shipped names and enforces the case rules.

## Provenance

Base OKLCH values were supplied directly (not derived) — see the `light`/`dark` values in the pre-#3041 `tokens.json` (now `mycorrhizal.json`).
Hex/RGB were computed from OKLCH using the exact CSS Color Module 4 conversion (OKLCH → OKLab → linear
sRGB → gamma-companded sRGB, via the standard Björn Ottosson matrices — same math browsers use natively
for `oklch()`). All 16 base tokens and every derived state land inside sRGB gamut with no clamping.

## Derived states — formulas and why

OKLCH's `L` channel is perceptually uniform, so state changes are expressed as `L`/`C` deltas rather than
picked by eye. Two different rules, because surfaces and interactive fills serve different purposes:

- **Surfaces** (`bone`, `parchment`, `paper` — backgrounds, not controls): hover/active nudge `L` *away
  from the extreme the surface stack sits at in that mode*. Light-mode surfaces are all high-`L`, so
  hover darkens slightly (`L −0.03`, active `L −0.05`); dark-mode surfaces are all low-`L`, so hover
  lightens slightly (`L +0.03`/`+0.05`). This distinguishes a hovered row/card from its resting state
  without fighting the mode's own lightness direction.
- **Interactive fills** (`mycelium`, `lichen` — buttons, active nav, accents): hover moves `L` *away from
  the fill's `contrastText`* by 0.05 (darken under a light label, lighten under a dark label), so the
  label keeps its AA contrast in the interaction state. Before #3076 this always darkened, which was a
  conventional press look but dropped Professional dark's hover labels to ~4.3:1.
- **Focus ring**: same `L` as base, `C +0.02`. Deliberately *not* the same as hover — a keyboard user
  tabbing through the UI needs focus to look visually distinct from mouse hover, not identical to it.
- **Disabled**: chroma cut to 25% of base, `L` pulled halfway toward `hypha` (the nearest neutral). Reads
  as "washed out" rather than just a dimmer version of the same color.
- **`hypha` (border) "strong"**: `C +0.03`, `L` pulled 30% toward `bark` (primary text) — for emphasized
  borders (focused input outline, selected card) without introducing a whole new hue.

## Contrast validation

Checked with the standard WCAG relative-luminance formula, not assumed:

| Pair | Light | Dark |
|---|---|---|
| Primary text on default background | 13.45 (AAA) | 13.70 (AAA) |
| Primary text on paper surface | 11.91 (AAA) | 11.90 (AAA) |
| Secondary text on default background | 7.17 (AAA) | 7.81 (AAA) |
| Brand-primary button label | white, 8.26 (AAA) | dark `bone`, 7.92 (AAA) |

These four rows are the palette's **whole** AAA claim — 7:1 for those specific token pairs, not for
every string the app renders. Secondary text on the *card* surfaces (`parchment`) is deliberately
AA-only at 6.35:1 (light) / 6.78:1 (dark), so the app-wide accessibility gate is WCAG 2.1 **AA**, and
AAA is claimed only where listed here. The claim is pinned two ways so it cannot silently regress:
`frontend/src/themeAccessibility.test.ts` recomputes these ratios from the live theme and fails if a
pair drops below its grade, and `frontend/e2e/accessibility.spec.ts` runs axe's
`color-contrast-enhanced` (SC 1.4.6) rule against the brand AppBar surface. If a token changes, the
test is the oracle — update the token and this table together, never the table alone.

**Important asymmetry**: in dark mode `mycelium` is bright (`L 0.75`), so a *light* button label fails
badly (1.73:1) — it needs a *dark* label instead. `mycorrhizal.json`'s `primary.contrastText` captures this
per-mode (`white` in light mode, dark `bone` in dark mode), matching exactly what MUI calls
`palette.primary.contrastText`. Disabled state contrast (~3.25:1) is intentionally below AA-normal —
WCAG 1.4.3 explicitly exempts inactive/disabled controls from the contrast requirement.

## Status colors (`russula`/`chanterelle`/`laccaria`/`moss`)

Supplied as OKLCH, same as the core 8 — but two needed correcting before going in, both caught by
actually computing hex/contrast rather than eyeballing the OKLCH values:

- **`moss` (success) was originally proposed as hex** (`#5E7258` light / `#8FA887` dark), which converts
  to `oklch(0.528 0.046 138.5)` / `oklch(0.703 0.055 138.1)` — only **2–6.5° of hue distance** from
  `mycelium` (145/140) and `lichen` (135), with near-identical chroma. A success badge would have read as
  "a shade of the brand color," not a distinct signal. Corrected to `oklch(0.54 0.130 155)` (light) /
  `oklch(0.62 0.130 155)` (dark): shifted to 10–20° of hue separation from both brand greens, *and*
  chroma boosted to match how saturated the other three status colors are (`C` 0.07–0.13) rather than the
  core palette's muted `C` 0.03–0.05 — hue and saturation both signal "this is a status color," not just
  hue alone.
- **`laccaria` (info) light mode** (`oklch(0.60 0.070 300)`, `#8677A4`) doesn't clear 4.5:1 with *any*
  label color — white peaks at 4.05:1, dark labels do worse. Corrected `L` 0.60 → 0.56
  (`oklch(0.56 0.070 300)`, `#7B6B98`) for a clean 4.77:1 with white.

- **Status colours as text (issue #1792).** The status tokens are also rendered as *text* (outlined chips,
  `color="error"`, the "On track" line), so each `base` must clear 4.5:1 on every surface tier. Light:
  `moss` -> `#0A6E3F`, `chanterelle` -> `#8A5A00` (now takes a **white** label), `laccaria` -> `#6A5A87`.
  Dark: `moss` -> `#3FAE72`, `russula` -> `#DE8579`, `laccaria` -> `#A898C7` (clears the elevated dialog
  paper, the hardest dark surface). Pinned by `themeAccessibility.test.ts`.

Each status role's `contrastText` in `mycorrhizal.json` records the verified label per mode. Two are
mode-dependent in the same way `mycelium`'s `contrastText` is (light label in light mode, dark `bone`
label in dark mode, since dark-mode fills sit at a higher `L`): `russula` and `laccaria`. `chanterelle` is
dark-label in *both* modes (it's light in both: `L` 0.75/0.78). `moss` follows the same white/dark-`bone`
split as `mycelium`.

Hover shades use the label-aware rule above; the old "always L −0.05" darken (and the `moss` L −0.04
exception) is superseded by #3076, which also holds every status `main` to the 3:1 non-text floor.

## Regenerating

The conversion is a straightforward OKLCH→sRGB implementation (no external color library needed — see
the matrices in the CSS Color 4 spec / Björn Ottosson's OKLab post if reimplementing). If a base token
changes, rerun the same derivation formulas above against the new value rather than hand-adjusting the
derived states, so the whole ramp stays internally consistent.

## Changes made when migrating to the theme schema (#3041)

Values are unchanged from `tokens.json` except one, found by the new checker:

- **light `border.strong`** `#A09277` -> `#918368` (OKLab L −0.05): it was 2.49:1 against
  `background.paper`, below the 3:1 floor for form-control borders. Now 3.03:1.

## Changes in #3076 (non-text contrast and hover labels)

The standard now applies WCAG 1.4.11 to every role used as a meaningful element, checks
`border.strong` on all three grounds, and checks the label on each `*.dark` hover fill. The values
below changed; everything else in the palette is untouched.

- **`secondary.main`** is a fill/non-text role (chart marks, switch tracks, timeline dots, filled
  controls), so it must clear 3:1 on every ground even though it is not text-legible. Mycorrhizal's
  pale sage could not exceed ~5.4:1 with dark text while staying 3:1 from the card, so the role moved
  to a deep moss/olive with a white label: light `#97A390` -> `#5C6140` (6.48:1), dark `#9BAA94` ->
  `#B0B598` with the dark label (8.17:1), keeping one hue across modes. Professional's grey
  secondary read as disabled, so it takes Info's teal (`#00798E` light / `#0C97AF` dark) and Info
  becomes a purple (`#5B4590` light / `#B2A3E1` dark), which also removed 12 colour-vision advisories.
  This supersedes the first fix (a mid-grey Professional secondary at 5.41:1).
- **mycorrhizal dark `border.strong`** `#7B6E53` -> `#8C7F63`: it was 2.53:1 on `surface.raised`, so a
  form-control border in a dark dialog missed the 3:1 floor. Now 3.21:1.
- **every `*.dark` hover shade** was re-derived with the label-aware rule above. The visible effect is
  that dark-mode pastel fills lighten on hover instead of darkening, which keeps their dark labels
  readable; light-mode fills with white labels still darken as before.

The old interaction states without a role in the new schema (`hover`/`active` on surfaces,
`focusRing`/`disabled` on brand fills) were dropped: the generated CSS carries only the roles in
`docs/design/theme-standards.md`, and `focus.ring` is derived (see `scripts/themes/derive.mjs`).
