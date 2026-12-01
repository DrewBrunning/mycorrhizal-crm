---
title: Accessibility
parent: Using Mycorrhizal
nav_order: 10
---

# Accessibility

This page says what accessibility standard Mycorrhizal aims for, what each colour theme is for, which system settings the app follows, and where it falls short.

## Conformance target

The web app targets **WCAG 2.1 level AA**. The one declared exception is the opt-in **Low contrast** colour theme, described below. How this is checked automatically (axe scans of every theme, reflow at 320px, text spacing and forced-colors tests) is described in [Testing](development/testing.html).

## Colour themes

Pick a colour theme under **Settings → Appearance → Color theme** (see [User Settings](settings.html)). The default is **Mycorrhizal**. Groups are shown in the picker as Everyday and Accessibility.

| Theme | Who it is for | Id | Group | Tier | Colour vision | AAA brand bar |
|---|---|---|---|---|---|
| Mycorrhizal | The default look. | `mycorrhizal` | Everyday | standard | — | Yes |
| Professional | A more neutral, businesslike palette. | `professional` | Everyday | standard | — | No |
| Graphite | People who see little or no colour; it carries meaning without relying on hue. | `graphite` | Everyday | standard | monochromacy | No |
| High contrast | People who need stronger text, border and focus contrast. | `high-contrast` | Accessibility | high-contrast | — | Yes |
| Low contrast | People who find high contrast glaring. See [Low contrast](#low-contrast). | `low-contrast` | Accessibility | low-contrast | — | No |
| Protanopia | Red-blind (protanopia) or red-weak colour vision. | `protanopia` | Accessibility | standard | protanopia | Yes |
| Deuteranopia | Green-blind (deuteranopia) or green-weak colour vision. | `deuteranopia` | Accessibility | standard | deuteranopia | No |
| Tritanopia | Blue-yellow colour vision differences. | `tritanopia` | Accessibility | standard | tritanopia | Yes |

**Tier** is the contrast claim each theme is tested against: `standard` themes meet WCAG AA, `high-contrast` meets AAA and beyond, and `low-contrast` deliberately claims neither. **AAA brand surface** means the top app bar's text and background pair meets the AAA 7:1 contrast ratio. Only Mycorrhizal, High contrast, Protanopia and Tritanopia make that claim. The rest of their palettes are tested to their tier. The full rules are in [Theme standards](design/theme-standards.html).

## Low contrast

> Low contrast is an opt-in comfort theme. Its text and borders knowingly fall below the WCAG AA contrast minimum, so some people will find it harder to read.

It is never selected automatically: the high-contrast preference below picks the High contrast theme, never Low contrast. It is also the only theme for which the automated `color-contrast` check is skipped.

## System settings the app follows

- **Light, dark or system default.** Under Appearance → Theme you can choose "Use system default", "Light mode" or "Dark mode". System default follows your device's light/dark preference (`prefers-color-scheme`) and updates live when it changes.
- **Mode and colour theme are separate choices.** The colour theme works together with light or dark mode. On the web, both are stored in that browser only and are not synced to your account.
- **Increased contrast (web).** If you have never chosen a colour theme in that browser and your system asks for more contrast (`prefers-contrast: more`), the High contrast theme is used. Choosing a theme yourself always wins, and only an explicit choice is saved.
- **Reduced motion.** When your system asks for reduced motion (`prefers-reduced-motion: reduce`), animations and transitions are effectively turned off and smooth scrolling is disabled, across the whole app.
- **Browser zoom and text spacing (web).** The layout reflows down to a 320px-wide viewport (equivalent to 400% zoom) and tolerates user-increased text spacing. Pinch-zoom is not blocked. Forced-colors mode is also tested.

## Known limitations

Open accessibility problems are tracked on GitHub: [open issues labelled accessibility](https://github.com/DrewBrunning/mycorrhizal-crm/issues?q=is%3Aissue+is%3Aopen+label%3Aaccessibility). If you hit a barrier, please open an issue there.
