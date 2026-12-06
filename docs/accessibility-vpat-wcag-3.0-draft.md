---
title: Exploratory WCAG 3.0 draft report
parent: Using Mycorrhizal
nav_order: 12
---

# Exploratory WCAG 3.0 draft report

> **This report is exploratory. It is not a conformance claim.** It records how Mycorrhizal CRM stands against one specific Working Draft of WCAG 3.0, to show where that draft would push the project early. WCAG 3.0 is a draft that W3C says will change and that does not replace WCAG 2.x. The project's declared target stays **WCAG 2.2 level AA**, evidenced by the [WCAG 2.2 conformance report](accessibility-vpat-wcag-2.2.html) and the [Accessibility](accessibility.html) page. Nothing here changes that claim, and no WCAG 3.0 level or tier is claimed.

| | |
|---|---|
| **Draft evaluated** | *W3C Accessibility Guidelines (WCAG) 3.0*, **W3C Working Draft 10 September 2026** |
| **Dated URL** | <https://www.w3.org/TR/2026/WD-wcag-3.0-20260910/> |
| **Latest-version URL** | <https://www.w3.org/TR/wcag-3.0/> (the date was re-checked on 2026-12-03: it still resolved to the 10 September 2026 draft) |
| **Report date** | 2026-12-03 |
| **Product and version** | Mycorrhizal CRM web app and Android app; source at `origin/main` commit `5af145a3c` (after release v1.7.0, in the v1.8.0 milestone) |
| **Tracking issue** | [#3209](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3209) |
| **Who and how** | Self-assessment by the project, not a third-party audit. Mostly a mapping of existing WCAG 2.2 evidence plus targeted code review; see [How this was evaluated](#how-this-was-evaluated) |

## Summary

- The draft lists **216 requirements** at **Developing** status (the only status this Working Draft includes; its own text says Exploratory requirements are left out of it and live in the Editor's Draft, so none was considered and skipped). **106** are core requirements, **74** supplemental, **35** assertions and 1 a recommended practice (counts by the draft's own labels).
- **Nothing here was newly tested with a browser or device.** A plain "Supports" rests on a test or code review already recorded in the 2.2 report (or, for pointer visibility, a code search). Where a requirement is "Supports †", the evidence is the existing WCAG 2.2 evidence, which already tests a close WCAG 2.2 criterion (see the [comparison](#comparison-with-wcag-22)). Where there is no such evidence, or the draft's own measure is not yet defined, the row is **Not Evaluated**.
- The 2.2 work carries over to most of the interaction, keyboard, focus, reflow, contrast and authentication requirements. The new ground is cognitive and wording requirements (abbreviations, machine-readable dates, help and feedback, error persistence, step lists) and the organisational **assertions**, which are statements about process and are not evaluated here.
- Five gaps were found and filed, and the web fixes have since landed: [#3235](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3235) (dates have no `<time>` equivalent), [#3236](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3236) (abbreviations never explained), [#3237](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3237) (no in-app feedback route), [#3238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3238) (error messages vanish after 8 seconds), [#3239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3239) (steppers do not expose the step list or current step programmatically).

## How this was evaluated

1. **Draft pinned and read.** The 10 September 2026 Working Draft was read in full: sections 1 (introduction and status levels), 3 (conformance) and 4 (reporting), and the text of all 216 Developing requirements in section 2.
2. **Existing WCAG 2.2 evidence reused, not re-run.** Where a draft requirement is a close relative of a WCAG 2.2 criterion, the remark names that criterion and the row is marked **†**. The 2.2 report tested the new 2.2 criteria on 2026-12-02 and 2026-12-03 (a Playwright walk of every web route at three viewport sizes, a Pixel 8a and emulator walk for Android), and carries the WCAG 2.1 audits and the automated suite (axe sweep with every theme, keyboard walk, 320px reflow, text spacing, forced colors, palette checks, Android probe) for the rest. The route coverage is enforced by `a11yRouteCoverage.vitest.ts` against `frontend/src/App.tsx`. None of those suites was re-run for this report: they run in CI, and no product code changed.
3. **Targeted code review** for the requirements WCAG 2.2 does not cover: `grep` and reading of `frontend/src` for `<time>`, `<abbr>`, steppers, snackbar timing, feedback links, keyboard shortcuts and `cursor` styling; the English strings in `frontend/src/i18n/locales/en.json`. Findings from code reading were not confirmed by rendering the page with a screen reader.
4. **What was not done:** no new screen-reader, TalkBack or usability testing; the Android import flow, Android notification and snackbar behaviour were not walked; no requirement whose measure the draft marks "to be determined" was measured.

Terms: **Supports** means met. **Supports †** means met on the strength of the cited WCAG 2.2 evidence, not re-tested against the draft's own wording. **Partially Supports** means some content does not meet it. **Does Not Support** means most content does not. **Not Applicable** means the requirement does not apply. **Not Evaluated** means it could not be verified here and **is not claimed**; the remark says why. Requirement types: **C** core, **S** supplemental, **A** assertion.

## Conformance scope

The draft (section 3.2.2) requires a claim to name the product, page/views, processes or components in scope and to include everything testable within it. This report is not a claim, but evaluates this scope so the rows are comparable with the 2.2 report.

- **In scope, web:** the React web app at every route in `frontend/src/App.tsx` (the `/register` and `/login` pages, the dashboard, contacts and contact detail, prep view, notes, activities, occasions, settings and data, network, map, households, circles, tags, shares, trash, search, entities, audit and the admin pages), in **all eight shipped colour themes** (Mycorrhizal, Cornflower, Inkcap, Gentian, Lichen, Violet Cort, Indigo Milkcap, Wild Orchid) in light and dark mode.
- **In scope, Android:** the native Android app, applied to the draft's non-web wording as WCAG2ICT does for 2.2. Android is only partly covered by the existing evidence, so most Android cells are Not Evaluated or "†".
- **Out of scope:** text users enter themselves (notes, activity text, custom field values), the CardDAV/CalDAV endpoints (protocol, no UI), and the documentation site.
- **Accessibility support set** (draft section 3.2.1.1): the draft says its *default* set is not yet defined. The browsers and assistive technology behind the existing evidence are Chromium (Playwright) and Orca on Linux for the web, and TalkBack on a Pixel 8a and an emulator for Android. Safari/VoiceOver and NVDA/JAWS were not tested.

### Views and processes evaluated

The draft allows a scope of pages/views and processes (every unique step of a process must be among the views). The processes that matter most for this product, and the evidence behind each, are:

| Process | Views and steps | Evidence |
|---|---|---|
| Sign in | Sign-in, two-factor code or passkey, session-expired gate | 2.2 report rows 3.3.8, 3.3.1, 2.2.1 (code) |
| Add a contact | Contacts list, add dialog, contact edit form | 2.4.11 walk including the add-contact dialog |
| Import | Upload, map columns, custom fields, review, done | 2.4.11 walk, 3.3.7 (code), steppers (this report) |
| Search | Ctrl+K and global search, search results | Keyboard walk, 2.4.5 |
| Share | Share contact dialog, shares pages, standing shares | Code reading only (this report) |
| Data and account | Settings, data export, delete account | Code reading only (this report) |

## Conformance model and scoring

The draft changed its conformance model since earlier versions: conformance (section 3.2) is **met when every core requirement is satisfied for the defined scope**, and levelling moved to the *reporting* section (4), which the draft marks **Exploratory** and describes as advice. Section 4 offers two competing proposals: cumulative **reporting tiers** (1 avoid physical harm, 2 foundational access, 3 conformance, then Bronze, Silver, Gold, whose supplemental and assertion counts are still "TBD"), and an alternative of scoring toward conformance with Bronze, Silver and Gold awards afterwards.

- **Scoring was not applied.** Both proposals are unfinished (the thresholds are literally "TBD") and the draft's own text invites comment on which to use, so a score would be invented.
- **No tier is claimed.** The draft assigns each core requirement a harm tag (Physical Harm, Risk, Barrier, Friction); this report did not map all 216 requirements to tags.
- **Critical errors.** The earlier Bronze/Silver/Gold proposal had a *critical errors* concept; **this Working Draft has no critical-errors list**. The nearest equivalent is the Physical Harm and Risk tags, so those were checked first: every requirement in guideline 2.6.1 *Avoid physical harm* (flashing, motion, haptics, audio shifting, triggers) and 2.10.1 *Risk* (consequences of choices). Result: 2.6.1 has no failure (the app has no flashing content, and the one animated element, the network graph, settles under reduced motion), but 2.10.1 *Consequences of choices explained* is Not Evaluated, so a Risk-tag requirement is unverified.
- **Assertions** (type A) are documented statements an organisation makes about its process. The project has made none of them for this draft, so they are Not Evaluated and no issue is filed: an assertion is a decision to adopt a process, not a defect.

## Comparison with WCAG 2.2

| Draft area | Already covered by the WCAG 2.2 work | New in the draft (not covered by 2.2) |
|---|---|---|
| Keyboard, focus and pointer (2.3, 2.4) | 2.1.1, 2.1.2, 2.4.3, 2.4.7, 2.4.11, 2.5.1, 2.5.2, 2.5.7, 2.5.8 and the keyboard walks | Custom-shortcut conflicts and remapping (2.4.1); pointer pressure/speed; "pointer accessible" focus rule (2.4.5); focus indicator *size* (the AAA 2.4.13 equivalent is not assessed) |
| Text, contrast, reflow (2.1.8, 2.2.1, 2.12.3) | 1.4.1, 1.4.3, 1.4.4, 1.4.10, 1.4.11, 1.4.12, 1.3.4 | The draft's contrast, spacing and margin *measures* are "to be determined"; text customisations retained when exporting or printing |
| Names, roles, errors (2.3.5, 2.5) | 1.1.1, 2.5.3, 3.3.1 to 3.3.4, 4.1.2, 4.1.3 | Error messages persist until resolved; errors shown in more than one way; error collocation |
| Orientation, steps, structure (2.7) | 1.3.1, 2.4.2, 2.4.6 | A *programmatic* list of steps and the current step; labelled sections; ordered-content markers |
| Cognitive and process (2.9, 2.10, 2.11) | 3.2.6, 3.3.7, 3.3.8 (cognitive tests, redundant entry, help) | Deceptive preselections, consequences of choices, disabled-control explanations, progress saved, feedback mechanism |
| Wording (2.2.2, 2.2.3) | 3.1.1, 3.1.2 | Abbreviations explained, machine-readable dates and numbers, plain-language requirements |
| Media (2.1.4 to 2.1.7, 2.1.9, 2.12.4) | Not applicable (no media) | Not applicable |
| Assertions and reviews (type A) | None | All of them: process statements the project has not made |

## Table 1: Images, text and wording (guidelines 2.1 and 2.2)

| Requirement (type) | Web | Android | Remarks and explanations |
|---|---|---|---|
| 2.1.1 Image alternatives: Images detectable, Decorative images hidden, Image alternatives available, Image alternatives equivalent (C) | Supports † | Supports † | 2.2 report row 1.1.1: axe name rules on every route, `accessibleNames.spec.ts`, Android `assertAccessibleSemantics`. Equivalence of the text alternatives was not reviewed against the draft's "equivalent purpose" wording. |
| 2.1.3 Non-text content not relied on (C) | Supports † | Supports † | As 2.1.1. |
| 2.1.4 Transcripts, 2.1.5 Captions, 2.1.6 Audio descriptions, 2.1.7 Sign language, 2.1.9 Accessible media player (all requirements, C/S/A) | Not Applicable | Not Applicable | The app embeds no audio or video (2.2 rows 1.2.x). Guidelines 2.1.2 *Figure captions* and 2.12.2 *Control text* contain no requirements in this draft. |
| 2.1.8 Hue not relied on (C) | Supports † | Supports † | 1.4.1; Inkcap theme carries meaning without hue. |
| 2.1.8 Graphical object contrast sufficient (C) | Supports † | Supports † | 1.4.11 (3:1 for parts needed to understand content). The draft's own "minimum contrast ratio test" is not specified. |
| 2.1.8 Visual depth, Sound, Spatial audio not relied on (C) | Not Applicable | Not Applicable | No depth, sound or spatial audio is used. |
| 2.2.1 Blocks of text readable (minimum), Text style readable (minimum), Blocks of text adjustable, Text style adjustable (C) | Not Evaluated | Not Evaluated | The draft's values are literally "@@ [values to be determined]", so there is nothing to measure against. WCAG 2.2 1.4.12 text spacing passes on the web (tested by injecting spacing overrides) and 1.4.4/1.4.10 pass. No issue: draft wording too unstable to act on. |
| 2.2.1 Text contrast sufficient (minimum) (C) | Not Evaluated | Not Evaluated | Measure "to be determined". 1.4.3 (WCAG 2 ratio) passes in every theme the app selects or defaults to; Lichen is a deliberate lower-contrast opt-in, as stated in the 2.2 report. No issue: as above. |
| 2.2.1 Text size adjustable (C) | Supports † | Supports † | 1.4.4: 200% and 400% reflow; Android layouts tested at font scale 2.0. |
| 2.2.1 Text color adjustable (C) | Supports † | Not Evaluated | Forced-colors mode is tested on the web (2.2 evidence); Android user colour overrides were not tested. |
| 2.2.1 Blocks of text readable (enhanced), Text style readable (enhanced) (S) | Not Evaluated | Not Evaluated | Values "to be determined". No issue: as above. |
| 2.2.1 Text contrast sufficient (enhanced) (S) | Partially Supports | Partially Supports | Gentian (high-contrast tier) meets AAA; the other themes are tested to AA and only the app bar pair is AAA. The draft's measure is undefined, so no issue: supplemental and unstable. |
| 2.2.1 Text customizations retained (S) | Not Evaluated | Not Evaluated | Whether exports and printouts keep the user's text settings was not checked. No issue: supplemental, no defined measure. |
| 2.2.2 Text detectable (C) | Supports † | Supports † | 1.4.5: text is real text, with no images of text. |
| 2.2.2 Human language detectable (C) | Partially Supports | Partially Supports | The interface language is exposed (`<html lang>` follows the UI language; Android uses the system locale, 3.1.1). Text users enter themselves is not marked with its language. No issue: user-entered text is outside the scope and the draft's exception wording is unstable. |
| 2.2.2 Numerical metadata available (C) | Supports | Partially Supports | Dates and times render through `frontend/src/components/FormattedDate.tsx`, which emits `<time dateTime="…">` with an ISO 8601 value (date-only for calendar days and birthdays, a full instant for timestamps, an interval for activity ranges) while the visible text stays in the user's Date format. Issue [#3235](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3235). Android's activity, note, dashboard-reminder and reminder-list dates put the raw ISO value in the accessible name (`MachineReadableDate.kt`); other date surfaces were not converted. |
| 2.2.3 Abbreviations explained (C) | Supports | Partially Supports | The first rendered use of CardDAV, CalDAV, API, CSV, VCF, vCard, JSON and OIDC is an `<abbr title>` from `frontend/src/components/Abbr.tsx`, with expansion translations under the `glossary` key group in all five locales. Issue [#3236](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3236). Android has no `<abbr>` equivalent; the same translations are available on a Glossary screen under Settings > About, not inline at first use. |
| 2.2.3 Summaries available (C) | Not Applicable | Not Applicable | The only long-form text is user-entered notes and activity text, which is outside the scope. |
| 2.2.3 Diacritics available (C) | Not Evaluated | Not Evaluated | Whether any shipped locale (en, de, es, fr, it) has a version that drops diacritics was not assessed. No issue: the draft's "applies when" wording is not settled. |
| 2.2.3 Non-literal language explained, Common words used, No nested clauses, No unnecessary words (S) | Not Evaluated | Not Evaluated | Needs a plain-language review of the English strings, which has not been done. No issue: a review, not a defect. |
| 2.2.3 Clear language review, Visual aids review (A) | Not Evaluated | Not Evaluated | Assertions: see [Conformance model](#conformance-model-and-scoring). |

## Table 2: Interactive components and input (guidelines 2.3 and 2.4)

| Requirement (type) | Web | Android | Remarks and explanations |
|---|---|---|---|
| 2.3.1 Default focus indicator used (S) | Does Not Support | Does Not Support | The app deliberately replaces the browser/system indicator with a themed `:focus-visible` outline so it meets contrast in every theme. No issue: this is a design decision that satisfies the core requirement below. |
| 2.3.1 Focus indicator contrast sufficient (C) | Supports † | Supports † | 2.4.7 and 1.4.11: the outline uses the `border.strong` token and meets 3:1 in every theme the app selects or defaults to; Android draws a focus ring in the theme colour. |
| 2.3.1 Focus indicator size sufficient (S) | Not Evaluated | Not Evaluated | The WCAG 2.2 AAA equivalent (2.4.13 Focus Appearance) was out of scope of the 2.2 report, and the draft's size measure is not defined. No issue: as above. |
| 2.3.1 Focus indicator style guide (A) | Not Evaluated | Not Evaluated | Assertion. `docs/design/theme-standards.md` documents the focus tokens, but no assertion is made. |
| 2.3.2 Pointer activation indicated (minimum), Pointer activation indicated (enhanced), Pointer contrast sufficient, Default pointer used, Enhanced pointer available (C/S) | Not Applicable | Not Applicable | The app draws no pointer of its own. `cursor: none` is not used, and the pointer is the browser's or platform's. No issue. |
| 2.3.2 Pointer focus indicated, Pointer visible (C) | Supports | Not Applicable | No style hides the pointer (a search of the frontend sources for `cursor: none` found nothing). Not tested with a screen magnifier. |
| 2.3.3 Focus relevant (C) | Supports † | Supports † | The closed navigation drawer's invisible items no longer take keyboard focus on Android ([#3223](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3223)), and the web walk found no focus on hidden controls. "Groups of repeated interactive elements" is not defined in the draft, so that part is not assessed. |
| 2.3.3 Focus retained (S) | Not Evaluated | Not Evaluated | Whether a user can focus a modal or popup and return to the full view in a few steps was not walked. |
| 2.3.3 Focus order meaningful (C) | Supports † | Supports † | 2.4.3 and 1.3.2: document order is asserted against focus order; Android focuses the screen title on entry. |
| 2.3.4 Consistent interactions, Conventional pattern used (A) | Not Evaluated | Not Evaluated | Assertions. |
| 2.3.4 Consistent control location (S) | Supports † | Not Evaluated | 3.2.3 and 3.2.4: one shell and drawer on every web route. |
| 2.3.5 Interactive element contrast sufficient (C) | Supports † | Supports † | 1.4.11. |
| 2.3.5 Interactive element names available (C) | Supports † | Supports † | 3.3.2 and 4.1.2: labels are visible and programmatic. |
| 2.3.5 Changes to elements notified (C) | Supports † | Not Evaluated | 4.1.2 and 4.1.3: save, restore and failure announcements are asserted on the web. |
| 2.3.5 Input constraints used (C) | Not Evaluated | Not Evaluated | Whether every field's constraints are available (format hints, limits) was not reviewed. |
| 2.3.5 Label included in programmatic name (C) | Supports † | Supports † | 2.5.3: `label-content-name-mismatch` is a blocking rule. |
| 2.3.5 Roles, values, states, properties available (C) | Supports † | Supports † | 4.1.2 (axe ARIA rules; Android probe). |
| 2.4.1 Keyboard operable, Keyboard accessible, Bidirectional navigation (C) | Supports † | Supports † | 2.1.1 and the Tab/Shift+Tab keyboard walks; Android has a D-pad and hardware-keyboard walk. |
| 2.4.1 Custom keys documented (S) | Supports | Not Applicable | The only custom command, Ctrl/⌘+K, is shown as a hint in the global search field (`frontend/src/components/GlobalSearch.tsx`). |
| 2.4.1 No keyboard conflicts (C) | Partially Supports | Not Applicable | Ctrl/⌘+K is a modifier combination (so 2.1.4 passes) but is also the browser's own search shortcut in some browsers, and the app offers no way to remap it. No issue: the right fix (a different key or a remap setting) is a product decision, and the draft wording is unstable. |
| 2.4.1 Focus placed (S) | Not Evaluated | Not Evaluated | Restoring focus after returning from another context was not walked. |
| 2.4.1 No keyboard traps (C) | Supports † | Supports † | 2.1.2: the keyboard walk fails on a trap; dialogs release on Escape. |
| 2.4.1 Focus user-controlled (C) | Supports † | Supports † | 3.2.1. The one automatic move is focusing the page title after navigation the user requested (2.4.2). |
| 2.4.1 Focus movement relevant (S) | Supports † | Supports † | As 2.3.3; skip links are the permitted exception. |
| 2.4.2 Navigation keys described (S) | Supports † | Not Applicable | No keyboard action beyond common techniques and the documented Ctrl/⌘+K is needed; the network graph has button alternatives (2.5.1). |
| 2.4.2 No repetitive adjacent interactive elements (S) | Not Evaluated | Not Evaluated | Not searched for. |
| 2.4.2 Keyboard effort comparable (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.4.3 Pointer activation controllable (C) | Supports † | Supports † | 2.5.2: standard MUI and Compose controls act on release. |
| 2.4.3 Simple pointer input available (C) | Supports † | Supports † | 2.5.1 and 2.5.7: no path-based gesture or drag is the only way. |
| 2.4.3 Consistent pointer cancellation (S) | Supports † | Supports † | 2.5.2. |
| 2.4.3 Pointer pressure, Pointer speed not relied on (C) | Supports † | Supports † | No function depends on pressure or speed. |
| 2.4.4 Speech not relied on (C) | Supports † | Supports † | Nothing requires speech. |
| 2.4.4 Real-time text available, Generated speech testing (C/A) | Not Applicable | Not Applicable | No real-time voice communication or voice input system. |
| 2.4.5 Hover or focus content dismissible, Hover content persistent, Hover or focus content persistent (C/S) | Supports † | Not Applicable | 1.4.13: MUI tooltips are dismissible with Escape, hoverable and persistent. |
| 2.4.5 Path-based gesture not relied on (C) | Supports † | Supports † | 2.5.1 and 2.5.7. |
| 2.4.5 Input method flexible (S) | Not Evaluated | Not Evaluated | Switching input method mid-task was not tested. |
| 2.4.5 Body movements not relied on, Eye tracking not relied on (C) | Not Applicable | Not Applicable | No gross body movement or eye tracking is used. |
| 2.4.5 Pointer accessible (C) | Not Evaluated | Not Evaluated | Whether a drag that starts on a control moves focus to it was not tested. |
| 2.4.6 Biometrics not relied on (C) | Supports | Not Evaluated | Web sign-in offers a password and an optional passkey, and no biometric is required (3.3.8, tested by code). Android offers an optional biometric app lock; whether it always has a device-PIN fallback was not checked. |
| 2.4.6 Voice identification not relied on (C) | Not Applicable | Not Applicable | No voice identification. |

## Table 3: Errors, animation, layout and consistency (guidelines 2.5 to 2.8)

| Requirement (type) | Web | Android | Remarks and explanations |
|---|---|---|---|
| 2.5.1 Error notifications available (C) | Supports † | Supports † | 3.3.1: field errors are text and announced. |
| 2.5.1 Error suggestions provided (S) | Supports † | Supports † | 3.3.3. |
| 2.5.1 Errors indicated in multiple ways (S) | Not Evaluated | Not Evaluated | Whether errors use at least two cues (text, symbol, colour) was not checked per field. |
| 2.5.1 Error messages persistent (S) | Supports | Supports | Error snackbars no longer auto-hide: they stay until the user activates the close button or presses Escape, or until a newer snackbar replaces them (`SnackbarContext.tsx`). Android error snackbars use `showErrorSnackbar` (`core/ui/.../ErrorSnackbar.kt`) with an indefinite duration and a dismiss action. Field errors already persisted. Issue [#3238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3238). |
| 2.5.1 Errors associated (C) | Supports † | Supports † | 3.3.1 and 3.3.2: MUI helper text and labels. |
| 2.5.1 Error messages collocated (S) | Not Evaluated | Not Evaluated | Not checked. |
| 2.5.2 Errors preventable (C) | Supports † | Supports † | 3.3.4: Trash first, confirmation for permanent delete, an import review step. |
| 2.5.2 Submission status notified (S) | Supports † | Not Evaluated | 4.1.3 (`expectLiveAnnouncement`). |
| 2.5.2 Data entry validated (S) | Not Evaluated | Not Evaluated | When validation fires (on leaving a field or on submit) was not reviewed. |
| 2.5.2 Error prevention review (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.6.1 No flashing over threshold, No flashing over threshold (no exceptions) (C/S) | Supports † | Supports † | 2.3.1: no flashing content. |
| 2.6.1 No visual motion, No visual motion (no exceptions) (C/S) | Not Evaluated | Not Evaluated | The network graph's layout settles instantly under reduced motion, but how long it moves without that setting was not measured against the 5-second limit. No issue until measured. |
| 2.6.1 Trigger warning available, Haptic stimulation adjustable, Audio shifting adjustable (C) | Not Applicable | Not Evaluated | The web app has none. Android haptic feedback use was not audited. |
| 2.6.1 Safe content review (A) | Not Applicable | Not Applicable | The app shows only the user's own contacts, with no media. |
| 2.7.1 Conventional layout review (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.7.2 Page/view title available (C) | Supports † | Supports † | 2.4.2. |
| 2.7.2 Location within product review (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.7.2 All steps listed, Current step indicated (C) | Supports | Partially Supports | The contacts import dialog, the source-import wizard and circle/tag triage each render their `Stepper` as `role="list"` with the flow title as its accessible name, every `Step` as `role="listitem"`, and the active step with `aria-current="step"`. Issue [#3239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3239). Android import flows expose "Step X of Y" as a state description (`ImportStepProgress.kt`); the full step-name list is not exposed. |
| 2.7.2 Page/view change notified (C) | Supports † | Supports † | 2.4.2: route changes are announced and the screen title takes focus. |
| 2.7.2 Return to start supported (S) | Supports † | Supports † | The app name in the app bar links to `/`. |
| 2.7.2 Return to start prominent (recommended practice) | Not Evaluated | Not Evaluated | Recommended practices are informative and not required. |
| 2.7.3 Relationships detectable (S) | Supports † | Supports † | 1.3.1. |
| 2.7.3 Blocks of content available (minimum) (C) | Supports † | Supports † | 1.3.1 (axe structure rules). The draft's "sufficient surrounding space" is not measured. |
| 2.7.3 Sections labeled (C) | Supports † | Supports † | 2.4.6 and 1.3.1 (axe landmark rules). |
| 2.7.3 Heading structure available (S) | Supports † | Supports † | 2.4.6: the `heading-order` gate. |
| 2.7.3 Order detectable (C) | Supports | Partially Supports | The ordered content is the three steppers, now exposed as lists with each step an ordered list item (issue [#3239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3239)). Android import flows expose the current step and total position. Other ordered content, such as ranked results, was not searched for. |
| 2.7.3 Blocks of content available (enhanced) (S) | Not Evaluated | Not Evaluated | Not assessed. |
| 2.7.3 Clear structure review, Key information usability testing (A) | Not Evaluated | Not Evaluated | Assertions. |
| 2.7.4 Overlay content dismissible (C) | Supports † | Supports † | 2.1.2 and 1.4.13: dialogs and menus close on Escape or a close control. |
| 2.8.1 Consistent structural order, Consistent navigation order, Consistent navigation labels (S) | Supports † | Not Evaluated | 3.2.3 and 3.2.4 (one shell and drawer, shared labels). |

## Table 4: Process, risk, help and user control (guidelines 2.9 to 2.12)

| Requirement (type) | Web | Android | Remarks and explanations |
|---|---|---|---|
| 2.9.1 Automated entry allowed (C) | Supports | Supports | 3.3.8 (tested by code): paste and password managers are allowed on sign-in; Android uses autofill content types. |
| 2.9.1 Cognitive test alternatives available (C) | Supports | Supports | 3.3.8: no step asks the user to solve a puzzle, recall or transcribe without an assist, and a passkey is an alternative. |
| 2.9.2 Timeout adjustable (S) | Supports † | Supports † | 2.2.1: the session-expired gate re-authenticates in place without losing page state; Android quick capture stops auto-dismiss on interaction. |
| 2.9.2 No time limits, Time limits conveyed (S) | Not Evaluated | Not Evaluated | Whether the session lifetime is conveyed to the user at sign-in was not checked. |
| 2.9.2 No unnecessary time limits (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.9.3 Preselections visible (C) | Not Evaluated | Not Evaluated | Defaults that touch privacy (the share dialog's sensitive-field choices, import options) were not audited for visibility. |
| 2.9.3 Deceptive practices usability testing, Deceptive messaging expert review (A) | Not Evaluated | Not Evaluated | Assertions. |
| 2.9.4 Going back supported (S) | Supports | Not Evaluated | 3.3.7 (tested by code): Back in the import dialog keeps the file, mapping and row choices. |
| 2.9.4 No redundant entry (S) | Supports | Supports | 3.3.7 (tested by code). |
| 2.9.4 Progress saved (S) | Not Evaluated | Not Evaluated | Save-and-resume was not assessed for the import and contact forms. |
| 2.9.5 Required action available (S) | Supports † | Supports † | 3.3.2: required fields are labelled. |
| 2.9.5 Information requirements available at start, Process instructions available (S) | Not Evaluated | Not Evaluated | Whether the import dialog states its step count and needed file up front was not reviewed. |
| 2.9.6 Usability testing for unnecessary steps (A) | Not Evaluated | Not Evaluated | Assertion. |
| 2.10.1 Consequences of choices explained (C) | Not Evaluated | Not Evaluated | Some choices have warnings (the delete-account dialog and the contact share dialog show alerts), but sharing links, standing shares, API tokens and webhooks were not reviewed. This is a Risk-tag requirement, so it is the main unverified item. No issue: a review is needed before a defect can be written precisely. |
| 2.10.1 Consequences explained before agreement (S) | Not Applicable | Not Applicable | The app asks the user to enter no legal agreement. |
| 2.10.1 Diverse disabilities considered, Algorithm inclusivity review (A) | Not Evaluated | Not Evaluated | Assertions. |
| 2.10.2 Inclusive data set, No harm from algorithms (A) | Not Applicable | Not Applicable | The project trains no models and makes no algorithmic decisions about users. |
| 2.11.1 Consistent help available (S) | Not Applicable | Not Applicable | 3.2.6 is Not Applicable: a self-hosted app with no operator support channel. |
| 2.11.1 Contextual help available (S) | Supports † | Not Evaluated | Per-section "About" info buttons describe what each section is for (2.2 row 3.2.6). |
| 2.11.1 Disabled controls explained (S) | Not Evaluated | Not Evaluated | About 329 `disabled=` sites in `frontend/src` and no shared pattern explaining why a control is disabled were found; judging each is a review of the whole UI. No issue: supplemental, and a per-control review is not implementable as one ticket. |
| 2.11.1 Sensory characteristics not relied on (C) | Supports † | Supports † | 1.3.3: instructions use visible labels. |
| 2.11.1 Supported decision-making review, Help usability testing (A) | Not Evaluated | Not Evaluated | Assertions. |
| 2.11.2 Feedback mechanism available (S) | Supports | Supports | The web account menu offers "Send feedback", opening the project's new-issue form in a new tab; its accessible name says it opens in a new tab. Android's Settings > About offers the same link. Issue [#3237](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3237). |
| 2.12.1 Assistive technology supported (C) | Supports † | Supports † | The WCAG 2.1 audits used Orca on the web and TalkBack on Android ([#1717](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1717), [#1718](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1718)). Other assistive technology was not tested. |
| 2.12.1 User settings supported (C) | Supports † | Supports † | The [Accessibility](accessibility.html) page: light/dark, increased contrast, reduced motion, zoom and text spacing, forced colors; Android follows system contrast. |
| 2.12.1 Virtual cursor supported (C) | Supports † | Supports † | Screen-reader passes (as above) used the virtual cursor and found no inaccessible content. |
| 2.12.1 Notifications adjustable (S) | Supports | Supports | Error notifications persist until dismissed and success/warning/info keep their fixed durations on web and Android (issue [#3238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3238)). Making every duration user-adjustable remains out of scope while the draft wording is unstable. |
| 2.12.3 Orientation supported (minimum), Orientation supported (enhanced) (C/S) | Supports † | Supports † | 1.3.4: no orientation lock on the web or in the Android manifest. |
| 2.12.3 Text reflow supported, Layout reflow supported (S) | Supports † | Supports † | 1.4.10: no horizontal page scroll at 320 CSS px. |
| 2.12.4 Page/view audio adjustable, Media alternatives searchable, Media alternatives controllable, Media chapters available (C/S) | Not Applicable | Not Applicable | No audio or video. |
| 2.12.5 Change of content notified (C) | Supports † | Not Evaluated | 4.1.3: live-region announcements for save, delete and failure. |
| 2.12.5 Change of focus notified (C) | Supports † | Supports † | 2.4.2 and 3.2.1: focus moves only on user navigation, and the new title takes focus and is announced. |
| 2.12.5 Change of user agent notified (C) | Not Applicable | Not Applicable | Nothing triggers a device or user-agent change. |

## Open issues linked from this report

| Issue | Requirement | Platform |
|---|---|---|
| [#3235](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3235) | 2.2.2 Numerical metadata available | Web |
| [#3236](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3236) | 2.2.3 Abbreviations explained | Web |
| [#3237](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3237) | 2.11.2 Feedback mechanism available | Web |
| [#3238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3238) | 2.5.1 Error messages persistent, 2.12.1 Notifications adjustable | Web |
| [#3239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3239) | 2.7.2 All steps listed and Current step indicated, 2.7.3 Order detectable | Web |

Every other row that is not Supports has a reason recorded in its remarks (a measure the draft has not defined, a supplemental or assertion-only item, or a review that needs doing first).

## Re-checking this report

WCAG 3.0 will publish further drafts. Before this report is cited, re-check the date at <https://www.w3.org/TR/wcag-3.0/>; if a newer draft exists, this report applies only to the 10 September 2026 one until it is redone. Report accessibility problems by opening an issue labelled `accessibility`, as the [Accessibility](accessibility.html) page describes.
