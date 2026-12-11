---
title: Accessibility
parent: Using Mycorrhizal
nav_order: 10
---

# Accessibility

This page says what accessibility standard Mycorrhizal aims for, what each colour theme is for, which system settings the app follows, and where it falls short.

## Conformance target

**Web.** The web app conforms to **WCAG 2.2 level AA**. The evidence is the [WCAG 2.2 conformance report](accessibility-vpat-wcag-2.2.html), a self-assessment (not a third-party audit) that goes criterion by criterion. The optional **Lichen** (low-contrast) colour theme is not an exception to this claim: it is a conforming alternate version, because the default and every other theme meet contrast criteria 1.4.3 and 1.4.11 and Lichen is reachable only from the settings UI (see [Low contrast](#low-contrast)). How this is checked automatically (axe scans of every theme, reflow at 320px, text spacing and forced-colors tests) is described in [Testing](development/testing.html).

**Android.** The Android app conforms to **WCAG 2.2 level AA**, applied through [WCAG2ICT](https://www.w3.org/TR/wcag2ict-22/), which adapts the criteria to non-web software; the same report covers it. The app uses the same colour themes and contrast tiers as the web app, and each theme's palette is checked against its tier's contrast floors. What is checked automatically:

- A nightly accessibility probe (`ComposeA11yChecksTest`, Android 14+, also runnable on demand) runs the Accessibility Test Framework's checks over the dashboard, a contact's detail and Settings in the Mycorrhizal, Gentian and Inkcap themes, and fails on a missing label. It also measures the contrast of the text it can see on screen against the theme tier's text floor. It is a probe, not a merge gate: its findings surface through the nightly failure alert.
- Every theme has a rendered screenshot in light and dark mode, so contrast is looked at, not only computed.
- Layouts are screenshot-tested at font scales 1.0 and 2.0.

These checks do not replace testing with TalkBack: that is done by hand, not by an automated test. Icon (non-text) contrast is covered by the palette checks and screenshots rather than by the probe.

## Colour themes

Pick a colour theme under **Settings → Appearance → Color theme** (see [User Settings](settings.html)). The default is **Mycorrhizal**. Groups are shown in the picker as Everyday and Accessibility.

| Theme | Who it is for | Id | Group | Tier | Colour vision |
|---|---|---|---|---|---|
| Mycorrhizal | The default look. | `mycorrhizal` | Everyday | standard | — |
| Cornflower | A crisp blue-and-white palette. | `cornflower` | Everyday | standard | — |
| Inkcap | People who see little or no colour; it carries meaning without relying on hue. | `inkcap` | Everyday | standard | monochromacy |
| Gentian | People who need stronger text, border and focus contrast. | `high-contrast` | Accessibility | high-contrast | — |
| Lichen | People who find high contrast glaring. See [Low contrast](#low-contrast). | `low-contrast` | Accessibility | low-contrast | — |
| Violet Cort | Red-blind (protanopia) or red-weak colour vision. | `protanopia` | Accessibility | standard | protanopia |
| Indigo Milkcap | Green-blind (deuteranopia) or green-weak colour vision. | `deuteranopia` | Accessibility | standard | deuteranopia |
| Wild Orchid | Blue-yellow colour vision differences. | `tritanopia` | Accessibility | standard | tritanopia |

**Tier** is the contrast claim each theme is tested against: `standard` themes meet WCAG AA, `high-contrast` meets AAA and beyond, and `low-contrast` deliberately claims neither. **AAA brand surface** means the top app bar's text and background pair meets the AAA 7:1 contrast ratio. Only Mycorrhizal, Gentian, Violet Cort and Wild Orchid make that claim. The rest of their palettes are tested to their tier. The full rules are in [Theme standards](design/theme-standards.html).

## Low contrast

> Lichen is an opt-in low-contrast comfort theme. Its text and borders knowingly fall below the WCAG AA contrast minimum, so some people will find it harder to read.

It is never selected automatically: the high-contrast preference below picks Gentian (the high-contrast theme), never Lichen. It is also the only theme for which the automated `color-contrast` check is skipped.

This does not weaken the conformance claim. Lichen is a conforming alternate version in WCAG's sense: the default theme and every other theme meet 1.4.3 and 1.4.11, Lichen is reachable only from the settings UI (which itself conforms), and you can always choose one of the others.

## System settings the app follows

- **Light, dark or system default.** Under Appearance → Theme you can choose "Use system default", "Light mode" or "Dark mode". System default follows your device's light/dark preference (`prefers-color-scheme`) and updates live when it changes.
- **Mode and colour theme are separate choices.** The colour theme works together with light or dark mode. On the web, both are stored in that browser only and are not synced to your account.
- **Increased contrast (web).** If you have never chosen a colour theme in that browser and your system asks for more contrast (`prefers-contrast: more`), the Gentian (high-contrast) theme is used. Choosing a theme yourself always wins, and only an explicit choice is saved.
- **Increased contrast (Android).** If you have never chosen a colour theme on that device and the system contrast level is high (Android 14 or later, Settings → Accessibility → Contrast → High), the Gentian (high-contrast) theme is used, and it follows the setting if you change it while the app is open. On Android 13 and earlier, and at the standard or medium level, nothing changes. Choosing a theme yourself, including the default, always wins.
- **Reduced motion.** When your system asks for reduced motion (`prefers-reduced-motion: reduce`), animations and transitions are effectively turned off and smooth scrolling is disabled, across the whole app.
- **Browser zoom and text spacing (web).** The layout reflows down to a 320px-wide viewport (equivalent to 400% zoom) and tolerates user-increased text spacing. Pinch-zoom is not blocked. Forced-colors mode is also tested.

## Android behaviour

- **TalkBack and the colour-theme picker (Android).** The picker is announced as one control, "Colour theme: *name*, drop-down list", rather than as separate swatches, name and arrow. In the open list each option announces its name and whether it is selected, and the selected option also shows a check mark. Lichen's low-contrast warning appears next to its option in the list, so it is read before you choose it, and it stays under the picker while Lichen is active.
- **Keyboard and D-pad focus (Android).** The element with focus gets a visible ring in the active theme's focus colour. It is drawn only when you navigate with a keyboard or D-pad, not on touch.
- **Stronger borders in high contrast (Android).** Gentian draws borders 2dp wide and the focus ring 3dp wide; every other theme uses 1dp borders and a 2dp focus ring, as on the web.

## Known limitations

The [WCAG 2.2 conformance report](accessibility-vpat-wcag-2.2.html) lists, criterion by criterion, how the app meets WCAG 2.2 A and AA, and links an issue for any gap. It is a self-assessment; criteria that existed in WCAG 2.1 are kept from regressing by the automated suite and were last checked by hand in earlier audits, as the report explains. Text you enter yourself (notes, custom field values) is outside the claim.

An [exploratory report against the WCAG 3.0 Working Draft](accessibility-vpat-wcag-3.0-draft.html) is also published. It is not a conformance claim and does not change the WCAG 2.2 AA target above; it is a self-assessment of where the project stands against a draft that W3C says will change.

Open accessibility problems are tracked on GitHub: [open issues labelled accessibility](https://github.com/DrewBrunning/mycorrhizal-crm/issues?q=is%3Aissue+is%3Aopen+label%3Aaccessibility). On Android, TalkBack behaviour is checked by hand rather than by an automated test, and the automated probe covers three screens in three themes (text contrast on screen was added in [#3169](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3169)). If you hit a barrier, please open an issue there.
