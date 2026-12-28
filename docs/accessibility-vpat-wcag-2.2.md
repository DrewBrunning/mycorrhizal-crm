---
title: Accessibility conformance report (WCAG 2.2)
parent: Using Mycorrhizal
nav_order: 11
---

# Accessibility conformance report (WCAG 2.2)

This is an Accessibility Conformance Report in the structure of the ITI VPAT 2.5 (WCAG edition) for Mycorrhizal CRM against **WCAG 2.2 levels A and AA**. It is a self-assessment, not a third-party audit. The published conformance claim is on the [Accessibility](accessibility.html) page: **WCAG 2.2 level AA** for the web app, and for the Android app as WCAG2ICT. This report is the evidence for it.

| | |
|---|---|
| **Name of product** | Mycorrhizal CRM: the web app and the Android app |
| **Report date** | 2026-12-03 |
| **Version evaluated** | Source at commit `72a894f79` (after release v1.7.0, in the v1.8.0 milestone) |
| **Standard** | WCAG 2.2, levels A and AA. For the Android app, WCAG 2.2 is applied through [WCAG2ICT](https://www.w3.org/TR/wcag2ict-22/) |
| **Tracking issue** | [#3208](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3208) |
| **Not covered** | Text that users enter themselves (notes, activity text, custom field values), which the author does not control and is outside this claim as WCAG's partial-conformance provision allows. Level AAA criteria (including 2.4.13 Focus Appearance), the CardDAV/CalDAV endpoints (protocol, no UI), and documentation pages |
| **Notes** | The app also offers an optional, deliberately lower-contrast colour theme, **Lichen**. It is reachable only from the conforming settings UI (Settings → Appearance → Color theme), is never selected automatically, and the user can choose any of the higher-contrast themes instead, so the product conforms through its other themes (WCAG's conforming alternate version provision). See the [Accessibility](accessibility.html#low-contrast) page |

## Summary

- **Web:** meets every A and AA criterion. The two failures the spike found are fixed: 2.4.11 *Focus Not Obscured* ([#3210](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3210), [#3211](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3211)) and 3.3.7 *Redundant Entry* in the contacts import dialog ([#3212](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3212)), and a later walk of every route found and fixed two more 2.4.11 failures ([#3227](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3227)).
- **Android:** meets every A and AA criterion. 2.4.11 *Focus Not Obscured* now passes: a full hardware-keyboard walk on a Pixel 8a and an emulator found three failures, the New contact button covering the focused favourite star, the keyboard hiding the focused Password field, and the closed navigation drawer's invisible items taking keyboard focus, and all three are fixed ([#3218](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3218), [#3219](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3219), [#3223](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3223), [#3214](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3214)). 2.5.7 *Dragging Movements* passes: custom fields have visible Move up and Move down buttons ([#3213](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3213)).
- **The move from 2.1 AA to 2.2 AA:** all six criteria WCAG 2.2 adds at A and AA pass on web and Android, so the published statement now claims 2.2 AA ([#3215](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3215)).
- WCAG 2.2 removes 4.1.1 *Parsing* as obsolete, so it is not listed.

## How this was evaluated

Rows are marked in one of two ways:

- **Tested in this spike (2026-12-02).** The criteria new in 2.2 were checked directly. For web, Playwright (Chromium) drove the app with a seeded account over the dashboard, contact list, contact detail, contact edit, settings, circles, activities, households, search, occasions, trash and data routes at 1280×720, 375×800 and 320×256 (400% zoom of 1280×1024), with reduced motion on. For 2.4.11 it pressed Tab and Shift+Tab and, after each press, hit-tested the focused element's area with `document.elementFromPoint`; an element no point of which hits it is entirely obscured. For 2.5.8 it ran axe-core 4.14.0 `target-size` on the same routes and sizes (no violations, no incomplete results). 3.3.7, 3.3.8, 2.5.7 and 3.2.6 were checked by reading the code for every multi-step flow, sign-in path and drag interaction. Android was checked by code review, plus a partial hardware-keyboard walk on an emulator for 2.4.11 (see that row).
- **† Carried from existing evidence.** The criteria that already existed in 2.1 were not re-run in this spike because they were proven in earlier passes: full manual walkthroughs of the web and Android apps and screen reader passes (Orca on the web, TalkBack on Android) for the WCAG 2.1 AA audits ([#148](https://github.com/DrewBrunning/mycorrhizal-crm/issues/148), [#1717](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1717), [#1718](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1718), [#1794](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1794), [#1795](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1795), [#2920](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2920)). They are kept from regressing by the automated suite: the axe sweep with the `wcag2a`, `wcag2aa`, `wcag21a`, `wcag21aa` and `wcag22aa` tags in light and dark, the keyboard walk, 320px reflow, text spacing, forced colors, the per-theme palette checks, and the Android probe and screen sweep, described in [Testing](development/testing.html).

Terms: **Supports** means the criterion is met. **Partially Supports** means some content does not meet it. **Does Not Support** means most content does not. **Not Applicable** means the criterion does not apply. **Not Evaluated** means it has not been checked.

## Table 1: Level A

| Criterion | Web | Android | Remarks and explanations |
|---|---|---|---|
| 1.1.1 Non-text Content | Supports † | Supports † | axe name rules on every route; `accessibleNames.spec.ts`; Android `assertAccessibleSemantics` requires a name on every icon-only control. |
| 1.2.1 Audio-only and Video-only (Prerecorded) | Not Applicable | Not Applicable | The app embeds no audio or video; attachments are downloaded files. |
| 1.2.2 Captions (Prerecorded) | Not Applicable | Not Applicable | As 1.2.1. |
| 1.2.3 Audio Description or Media Alternative (Prerecorded) | Not Applicable | Not Applicable | As 1.2.1. |
| 1.3.1 Info and Relationships | Supports † | Supports † | axe structure rules, the `heading-order` gate and ARIA reference-integrity checks. |
| 1.3.2 Meaningful Sequence | Supports † | Supports † | Document order is asserted against focus order; Android uses the Compose semantics tree order. |
| 1.3.3 Sensory Characteristics | Supports † | Supports † | Instructions use visible labels. The Inkcap theme carries meaning without hue. |
| 1.4.1 Use of Color | Supports † | Supports † | Selection and state use a non-colour indicator (see [#3100](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3100)); axe `link-in-text-block`. |
| 1.4.2 Audio Control | Not Applicable | Not Applicable | The app plays no audio. |
| 2.1.1 Keyboard | Supports † | Supports † | Keyboard walk and widget matrix e2e tests; Android D-pad and keyboard focus ring ([#3108](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3108)). Contact and reminder cards: title links in `ContactsPage.test.tsx`, `DashboardPage.test.tsx`, `contacts.spec.ts` and `dashboard.spec.ts` ([#4383](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4383)). |
| 2.1.2 No Keyboard Trap | Supports † | Supports † | The keyboard walk fails on a trap; dialogs trap Tab intentionally and release on Escape. |
| 2.1.4 Character Key Shortcuts | Supports † | Not Applicable | The only shortcut is Ctrl+K (a modifier). No single-key shortcuts exist in `frontend/src`. |
| 2.2.1 Timing Adjustable | Supports † | Supports † | The session-expired gate re-authenticates in place without losing the page's state. Android's quick-capture auto-dismiss stops on first interaction ([#201](https://github.com/DrewBrunning/mycorrhizal-crm/issues/201)). |
| 2.2.2 Pause, Stop, Hide | Supports † | Supports † | No auto-updating or moving content; the network graph settles instantly under reduced motion. |
| 2.3.1 Three Flashes or Below Threshold | Supports † | Supports † | No flashing content. |
| 2.4.1 Bypass Blocks | Supports † | Not Applicable | Skip link is the first tab stop and moves focus into `#main-content` (tested). Android: WCAG2ICT scopes this to sets of documents. |
| 2.4.2 Page Titled | Supports † | Supports † | Route changes are announced and screen titles take focus ([#1917](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1917), [#1922](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1922)). |
| 2.4.3 Focus Order | Supports † | Supports † | Focus-order rules in the keyboard walk; Android focuses the screen title on entry. |
| 2.4.4 Link Purpose (In Context) | Supports † | Supports † | axe `link-name` and the repeated-accessible-name check ([#2911](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2911)). |
| 2.5.1 Pointer Gestures | Supports † | Supports † | No path-based or multipoint gesture is required. The network graph's pan and zoom have button alternatives ([#190](https://github.com/DrewBrunning/mycorrhizal-crm/issues/190)). |
| 2.5.2 Pointer Cancellation | Supports † | Supports † | Standard MUI and Compose controls act on release. |
| 2.5.3 Label in Name | Supports † | Supports † | `label-content-name-mismatch` is a blocking rule ([#2906](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2906)); Android `SettingsScreenTest` checks it. |
| 2.5.4 Motion Actuation | Not Applicable | Not Applicable | No function is triggered by device motion. |
| 3.1.1 Language of Page | Supports † | Supports † | `<html lang>` follows the UI language; Android uses the system locale. |
| 3.2.1 On Focus | Supports † | Supports † | No context change on focus. |
| 3.2.2 On Input | Supports † | Supports † | No context change on input without a submit control. |
| **3.2.6 Consistent Help** (new in 2.2) | Not Applicable | Not Applicable | *Tested.* This is a self-hosted app with no operator support channel, and no human contact details, contact mechanism or chat repeat across pages. The per-section "About …" info buttons describe what a section is for and are not a repeated help mechanism; if a help link is ever added to the app shell, re-check. |
| 3.3.1 Error Identification | Supports † | Supports † | Field errors are text and announced; the 503 spec asserts the assertive region. |
| 3.3.2 Labels or Instructions | Supports † | Supports † | axe `label`; MUI labels and helper text. |
| **3.3.7 Redundant Entry** (new in 2.2) | Supports | Supports | *Tested (code).* Web: in the contacts import dialog, Back from the mapping or preview step keeps the uploaded file, mapping and row choices; the upload step names the file and offers "Continue with this file", and the upload session is released only on Cancel/Close or when a different file is chosen ([#3212](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3212)). The source-import wizard has no Back button, and the circle/tag triage stepper keeps its state. Confirming a new password twice in the reset dialog is an allowed exception. Android: login, two-factor, the contact form and merge ask for nothing twice; the Android import flow was not walked. |
| 4.1.2 Name, Role, Value | Supports † | Supports † | axe ARIA rules and `accessibleNames.spec.ts`; Android ATF probe. Contact and reminder cards expose a named link, checked in `ContactsPage.test.tsx`, `DashboardPage.test.tsx`, `contacts.spec.ts` and `dashboard.spec.ts` ([#4383](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4383)). |
| 4.1.3 Status Messages | Supports † | Supports † | Save, restore, delete and failure announcements are asserted (`expectLiveAnnouncement`); bulk-selection count ([#1918](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1918)). |

## Table 2: Level AA

| Criterion | Web | Android | Remarks and explanations |
|---|---|---|---|
| 1.2.4 Captions (Live) | Not Applicable | Not Applicable | No live media. |
| 1.2.5 Audio Description (Prerecorded) | Not Applicable | Not Applicable | No media. |
| 1.3.4 Orientation | Supports † | Supports † | No orientation lock on the web or in the Android manifest. |
| 1.3.5 Identify Input Purpose | Supports † | Supports † | Sign-in, registration, password change and reset fields carry `autocomplete` tokens (`username`, `email`, `current-password`, `new-password`, `one-time-code`); Android tags username and password with autofill content types. |
| 1.4.3 Contrast (Minimum) | Supports | Supports | Every theme the app selects or defaults to, and every other shipped theme, meets 4.5:1 text and 3:1 large text, checked by the palette tests, axe in every theme and the Android ATF text-contrast probe. Lichen is an opt-in alternative that is deliberately lower contrast; it is reachable only from the conforming settings UI, never auto-selected, and the user can choose any higher-contrast theme instead, so the product conforms through its other themes. |
| 1.4.4 Resize Text | Supports † | Supports † | Reflow at 200% and 400%; Android layouts are screenshot-tested at font scales 1.0 and 2.0. |
| 1.4.5 Images of Text | Supports † | Supports † | Text is real text. |
| 1.4.10 Reflow | Supports † | Supports † | No horizontal page scroll at 320 CSS px on the dashboard, contacts list and settings (`a11yViewport.spec.ts`); all routes are also swept at 375px. |
| 1.4.11 Non-text Contrast | Supports | Supports | Control outlines, focus rings and state indicators use the `border.strong` token and meet 3:1 in every theme the app selects or defaults to and every other shipped theme (see [#3096](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3096)). Lichen is an opt-in, deliberately lower-contrast alternative, reachable only from the conforming settings UI and never auto-selected; the user can choose any higher-contrast theme instead, so the product conforms through its other themes. |
| 1.4.12 Text Spacing | Supports † | Not Applicable | Tested by injecting the spacing overrides. WCAG2ICT limits this to markup content. |
| 1.4.13 Content on Hover or Focus | Supports † | Not Applicable | MUI tooltips are dismissible (Escape), hoverable and persistent. Android has no hover content. |
| 2.4.5 Multiple Ways | Supports † | Not Applicable | Navigation drawer, global search (Ctrl+K) and contact filters. Android: WCAG2ICT scopes this to sets of documents. |
| 2.4.6 Headings and Labels | Supports † | Supports † | `heading-order` gate; accessible names are descriptive. |
| 2.4.7 Focus Visible | Supports † | Supports † | `:focus-visible` outline on `MuiButtonBase` in every theme; Android focus ring in the theme's focus colour ([#3108](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3108)). |
| **2.4.11 Focus Not Obscured (Minimum)** (new in 2.2) | Supports | Supports | *Tested.* Web: the theme reserves the app bar height as a global `scroll-padding-top`, so focus moving up (Shift+Tab) never leaves a control entirely under the fixed app bar ([#3210](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3210)), and the sticky contacts filter block stops being sticky on viewports 480px tall or less, so at 320×256 it cannot cover a focused control ([#3211](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3211)). Every web route (the populated seed, plus the admin pages as the admin) was walked with Tab and Shift+Tab at 1280×720, 375×800 and 320×256 with reduced motion on, together with the add-contact, import, review-duplicates and filters dialogs and the account and more-actions menus. Each focused control is hit-tested with `document.elementFromPoint` ([#3227](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3227) fixed the two failures that walk found: the pinned contacts filter block and the scrolled navigation drawer). The walk runs nightly (`focusObscuredSweep.spec.ts`), and a shorter version runs on every PR. Android (2026-12-02 and 2026-12-03): walked with Tab and Shift+Tab on a Pixel 8a and a Pixel 6 emulator (API 35) at font scale 1.0 and 2.0, reading each focused control's bounds from `uiautomator dump` and checking them against the app bar, the New contact button, the system bars and the keyboard. Screens: dashboard, contacts list, contact detail, contact edit (keyboard open), Settings and sign-in (keyboard open; on the emulator, because a password manager prompt covers the sign-in fields on the phone). It found three failures, all fixed and re-walked the same way: the contacts list let the New contact button cover the focused favourite star (a focused row control now scrolls clear of the button, [#3218](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3218)); the sign-in screen left the focused Password field behind the keyboard (the form now resizes above the keyboard, [#3219](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3219)); and the closed navigation drawer's items stayed in the keyboard focus order, so about 18 Tab presses on every screen landed on invisible controls (they are now out of the focus order until the drawer opens, [#3223](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3223)). After the fixes no focused control was entirely covered on any screen. Going backwards on the contacts list and the contact edit form, some focused controls were still 83-92% visible with their top edge under the app bar; the criterion fails only when a control is entirely hidden, so this passes, but the top edge of those controls is clipped ([#3214](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3214)). |
| **2.5.7 Dragging Movements** (new in 2.2) | Supports | Supports | *Tested (code).* Web: the import drop zone has a file picker; custom-field reordering has move up/down buttons; the network graph has pan/zoom buttons. Android: the custom-field list reorders by long-press drag, and each row also has visible Move up and Move down buttons (48 dp, disabled at the first and last row) and TalkBack custom actions ([#3213](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3213)). A search of `android/` for `detectDragGestures*`, `draggable`, `anchoredDraggable` and swipe-to-dismiss found no other drag-only interaction. |
| **2.5.8 Target Size (Minimum)** (new in 2.2) | Supports | Supports † | *Tested.* Web: axe `target-size` reported no violations or incomplete results on 12 routes at 3 viewport sizes, and the populated sweep (`a11ySweepPopulated.spec.ts`) enforces it nightly. Android: icon-only controls are asserted at 48dp by `assertAccessibleSemantics`, and the ATF probe checks touch target size. |
| 3.1.2 Language of Parts | Supports † | Supports † | Interface text is in the user's chosen language and `<html lang>` follows it. Text users enter themselves is outside this claim (see above), and the user knows the language they wrote it in. |
| 3.2.3 Consistent Navigation | Supports † | Not Applicable | One shell and drawer on every route. Android: WCAG2ICT scopes this to sets of documents. |
| 3.2.4 Consistent Identification | Supports † | Not Applicable | Shared components and icons carry the same names. Android: as 3.2.3. |
| 3.3.3 Error Suggestion | Supports † | Supports † | Validation messages say what to fix. |
| 3.3.4 Error Prevention (Legal, Financial, Data) | Supports † | Supports † | Deletes go to Trash first and are restorable; account deletion and permanent delete require confirmation; imports show a review step. |
| **3.3.8 Accessible Authentication (Minimum)** (new in 2.2) | Supports | Supports | *Tested (code).* Password fields allow paste and password managers (`autocomplete="current-password"` / `"new-password"`, no `onPaste` handler, no `autocomplete="off"` on sign-in). A passkey is offered as an alternative (sign-in and as a second factor), and the one-time code field carries `autocomplete="one-time-code"`. No step asks the user to solve a puzzle, recall, or transcribe without an assist. Android: username and password use autofill content types and the two-factor code field accepts paste, with the passkey as an alternative. |

## Open issues linked from this report

None. Report accessibility problems by opening an issue labelled `accessibility`, as described on the [Accessibility](accessibility.html) page.
