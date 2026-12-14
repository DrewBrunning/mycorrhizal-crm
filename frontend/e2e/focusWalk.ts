import type { Page } from '@playwright/test';
import type { FocusStop, TabindexEntry, TabWalk } from './focusOrder';

/**
 * Playwright glue for the keyboard-focus invariants in `focusOrder.ts`.
 * Kept apart from the rules so vitest can import them without loading
 * Playwright (the same split as `a11yRetry.ts`).
 */

/** Marker attributes the walk drops on the elements it visits, cleared at the end. */
const EL_MARKER = 'data-tabwalk-el';
const FIRST_MARKER = 'data-tabwalk-first';
const PREV_MARKER = 'data-tabwalk-prev';

/**
 * The currently focused element, described for the rules. `followsPrevious` is
 * always null here: the walk computes it while it still holds the marker on the
 * previous stop.
 */
export async function describeActiveStop(page: Page): Promise<FocusStop & { tag: string }> {
  return page.evaluate(async () => {
    // Issue #3468: give layout/scroll two frames to settle after focus moves
    // before probing what covers the control. Checking in the same frame as
    // the focus change sampled mid-scroll geometry.
    const afterTwoFrames = () =>
      new Promise<void>((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(() => resolve())),
      );
    const isObscured = (node: HTMLElement) => {
      const r = node.getBoundingClientRect();
      const x0 = Math.max(r.left, 0);
      const x1 = Math.min(r.right, window.innerWidth);
      const y0 = Math.max(r.top, 0);
      const y1 = Math.min(r.bottom, window.innerHeight);
      // Wholly outside the viewport is not "covered by content" (e.g. the
      // skip link parked at left:-9999px); `rendered` and focus-visible rules own that.
      if (x1 <= x0 || y1 <= y0) return false;
      const label = node.closest('label');
      for (let i = 0; i < 5; i++) {
        for (let j = 0; j < 5; j++) {
          const hit = document.elementFromPoint(
            x0 + ((x1 - x0) * (i + 0.5)) / 5,
            y0 + ((y1 - y0) * (j + 0.5)) / 5,
          );
          if (hit && (node.contains(hit) || (label !== null && label.contains(hit)))) return false;
        }
      }
      return true;
    };
    const describe = (node: HTMLElement) => {
      const tag = node.tagName.toLowerCase();
      const id = node.id ? `#${node.id}` : '';
      const role = node.getAttribute('role');
      const text = (node.getAttribute('aria-label') ?? node.textContent ?? '')
        .trim()
        .replace(/\s+/g, ' ');
      const fallback = node.getAttribute('name') ?? node.getAttribute('type') ?? '';
      const name = text || fallback;
      const rect = node.getBoundingClientRect();
      const main = document.getElementById('main-content');
      return {
        label: `${tag}${id}${role ? ` [role=${role}]` : ''}${name ? ` "${name.slice(0, 50)}"` : ''}`,
        inMain: main ? main.contains(node) : false,
        inDialog: node.closest('[role="dialog"]') !== null,
        focusVisible: node.matches(':focus-visible'),
        rendered: rect.width > 0 && rect.height > 0,
        exposed: node.closest('[aria-hidden="true"]') === null && node.closest('[inert]') === null,
        obscured: isObscured(node),
      };
    };

    const el = document.activeElement as HTMLElement | null;
    if (!el) {
      return {
        tag: 'none',
        label: 'none',
        inMain: false,
        inDialog: false,
        focusVisible: false,
        rendered: false,
        exposed: false,
        obscured: false,
        followsPrevious: null,
      };
    }
    await afterTwoFrames();
    return { tag: el.tagName.toLowerCase(), ...describe(el), followsPrevious: null };
  });
}

/**
 * Presses Tab until the page has been covered.
 *
 * Two engine behaviours end the walk: Chromium parks focus on `<body>` between
 * the last and first stop (recorded as the wrap-around boundary, not lost
 * focus), while Firefox leaves `document.activeElement` on the last element and
 * the next Tab goes nowhere. A stalled element is therefore only an end-of-page
 * signal when no tabbable element follows it in the document; otherwise the
 * press genuinely did nothing (a trap or a swallowed Tab). `maxSteps` bounds a
 * page that never resolves either way (the violation, not a hang).
 *
 * Document order is decided per step by comparing the focused element with the
 * marker on the *previous* stop (`compareDocumentPosition`), never by an
 * absolute index: a list that re-renders or a toast that disappears elsewhere
 * on the page shifts every index but leaves relative order intact.
 */
export async function walkTabOrder(
  page: Page,
  maxSteps = 120,
  options: { direction?: 'forward' | 'backward' } = {},
): Promise<TabWalk> {
  const backward = options.direction === 'backward';
  const stops: FocusStop[] = [];
  let sawFirst = false;
  let pendingBody = 0;
  let lostFocus = 0;
  let stalled = 0;

  try {
    if (backward) {
      // Start from the bottom of the page with nothing focused, so the first
      // Shift+Tab lands on the last stop and the walk climbs back toward the
      // fixed app bar (WCAG 2.4.11: the failures only show on the way up).
      await page.evaluate(() => {
        (document.activeElement as HTMLElement | null)?.blur();
        window.scrollTo(0, document.documentElement.scrollHeight);
      });
    }
    for (let step = 1; step <= maxSteps; step++) {
      await page.keyboard.press(backward ? 'Shift+Tab' : 'Tab');
      const active = await page.evaluate(
        async ({ elMarker, firstMarker, prevMarker, backward }) => {
          // Issue #3468: let the browser finish scroll-into-view and the
          // focus ring transition (two frames) before deciding a control is
          // covered. The old same-frame probe was the flake.
          await new Promise<void>((resolve) =>
            requestAnimationFrame(() => requestAnimationFrame(() => resolve())),
          );
          const isObscured = (node: HTMLElement) => {
            const r = node.getBoundingClientRect();
            const x0 = Math.max(r.left, 0);
            const x1 = Math.min(r.right, window.innerWidth);
            const y0 = Math.max(r.top, 0);
            const y1 = Math.min(r.bottom, window.innerHeight);
            // Wholly outside the viewport is not "covered by content" (e.g. the
            // skip link parked at left:-9999px); `rendered` and focus-visible rules own that.
            if (x1 <= x0 || y1 <= y0) return false;
            const label = node.closest('label');
            for (let i = 0; i < 5; i++) {
              for (let j = 0; j < 5; j++) {
                const hit = document.elementFromPoint(
                  x0 + ((x1 - x0) * (i + 0.5)) / 5,
                  y0 + ((y1 - y0) * (j + 0.5)) / 5,
                );
                if (hit && (node.contains(hit) || (label !== null && label.contains(hit))))
                  return false;
              }
            }
            return true;
          };
          const describe = (node: HTMLElement) => {
            const tag = node.tagName.toLowerCase();
            const id = node.id ? `#${node.id}` : '';
            const role = node.getAttribute('role');
            const text = (node.getAttribute('aria-label') ?? node.textContent ?? '')
              .trim()
              .replace(/\s+/g, ' ');
            const fallback = node.getAttribute('name') ?? node.getAttribute('type') ?? '';
            const name = text || fallback;
            const rect = node.getBoundingClientRect();
            const main = document.getElementById('main-content');
            return {
              label: `${tag}${id}${role ? ` [role=${role}]` : ''}${
                name ? ` "${name.slice(0, 50)}"` : ''
              }`,
              inMain: main ? main.contains(node) : false,
              inDialog: node.closest('[role="dialog"]') !== null,
              focusVisible: node.matches(':focus-visible'),
              rendered: rect.width > 0 && rect.height > 0,
              exposed:
                node.closest('[aria-hidden="true"]') === null && node.closest('[inert]') === null,
              obscured: isObscured(node),
            };
          };

          const el = document.activeElement as HTMLElement | null;
          if (!el) {
            return {
              tag: 'none',
              label: 'none',
              inMain: false,
              inDialog: false,
              focusVisible: false,
              rendered: false,
              exposed: false,
              obscured: false,
              followsPrevious: null,
              sameAsFirst: false,
              stalledNow: false,
            };
          }

          if (!el.hasAttribute(elMarker)) {
            const win = window as unknown as { __tabwalkSeq?: number };
            win.__tabwalkSeq = (win.__tabwalkSeq ?? 0) + 1;
            el.setAttribute(elMarker, String(win.__tabwalkSeq));
          }

          const previousFirst = document.querySelector<HTMLElement>(`[${firstMarker}]`);
          const first = previousFirst ?? (el === document.body ? null : el);
          const prev = document.querySelector<HTMLElement>(`[${prevMarker}]`);
          const sameAsFirst = previousFirst !== null && previousFirst === el;
          const stalledNow = prev === el;
          // "Next" is the direction of travel: after the previous stop going
          // forward, before it going backward.
          const ahead = backward
            ? Node.DOCUMENT_POSITION_PRECEDING
            : Node.DOCUMENT_POSITION_FOLLOWING;
          const followsPrevious =
            prev && prev !== el ? (prev.compareDocumentPosition(el) & ahead) !== 0 : null;

          // Anchor the wrap-around marker on the first *recorded* stop. The
          // first Shift+Tab can land on <body> because the browser has not
          // wrapped to the last control yet; the caller counts that press as a
          // pending body and does not record it. Pinning the marker to <body>
          // (the old `if (!first)`) made sameAsFirst permanently false, so the
          // backward walk ran all 400 steps and the test raced its 30s timeout
          // (#3703). Re-anchor instead when the marked node has been replaced:
          // a loading -> loaded re-render can drop the attribute with the node.
          if (previousFirst === null && first !== null) first.setAttribute(firstMarker, '');
          if (prev && prev !== el) prev.removeAttribute(prevMarker);
          el.setAttribute(prevMarker, '');

          // Firefox leaves focus on the last element instead of wrapping to
          // <body>. Only treat that as end-of-page when nothing tabbable
          // follows it; otherwise the Tab press did nothing.
          const tabbable =
            'a[href], area[href], button, input, select, textarea, iframe, object, embed, ' +
            '[tabindex], audio[controls], video[controls], ' +
            '[contenteditable]:not([contenteditable="false"])';
          const isTabbable = (node: HTMLElement) => {
            if (node.tabIndex < 0 || (node as HTMLButtonElement).disabled) return false;
            if (node.getAttribute('type') === 'hidden') return false;
            if (node.closest('[aria-hidden="true"]') || node.closest('[inert]')) return false;
            const r = node.getBoundingClientRect();
            if (r.width <= 0 || r.height <= 0) return false;
            const style = getComputedStyle(node);
            return style.visibility !== 'hidden' && style.display !== 'none';
          };
          let atEnd = true;
          if (stalledNow) {
            for (const node of document.querySelectorAll<HTMLElement>(tabbable)) {
              if (node === el) continue;
              if ((el.compareDocumentPosition(node) & ahead) === 0) {
                continue;
              }
              if (isTabbable(node)) {
                atEnd = false;
                break;
              }
            }
          }

          const described = describe(el);
          // A stop can look covered for a moment while the page settles after
          // the Tab press: the skip link's focus ring is still leaving, a MUI
          // popup/ripple is mid-transition, or the browser's scroll-into-view
          // has not finished on a slow runner (#3225, #3247). Real obscuring
          // (a fixed bar, a pinned block) persists, so poll briefly and report
          // only if the control is still covered once the page is quiet.
          if (described.obscured) {
            const settleDeadline = performance.now() + 1_000;
            while (
              document.activeElement === el &&
              isObscured(el) &&
              performance.now() < settleDeadline
            ) {
              await new Promise<void>((resolve) => {
                requestAnimationFrame(() => setTimeout(resolve, 50));
              });
            }
            described.obscured = document.activeElement === el && isObscured(el);
          }

          return {
            tag: el.tagName.toLowerCase(),
            ...described,
            followsPrevious,
            sameAsFirst,
            stalledNow,
            atEnd,
          };
        },
        { elMarker: EL_MARKER, firstMarker: FIRST_MARKER, prevMarker: PREV_MARKER, backward },
      );

      if (active.tag === 'body') {
        pendingBody++;
        continue;
      }

      if (!sawFirst) {
        sawFirst = true;
        pendingBody = 0;
        stops.push(active);
        continue;
      }

      if (active.sameAsFirst) {
        return { stops, completed: true, lostFocus, stalled, steps: step };
      }

      if (pendingBody > 0) {
        lostFocus += pendingBody;
        pendingBody = 0;
      }

      if (active.stalledNow) {
        if (active.atEnd) {
          return { stops, completed: true, lostFocus, stalled, steps: step };
        }
        // A Tab that moved nothing with tabbable elements still ahead is the
        // defect; stop rather than spend the rest of the budget stalling.
        stalled++;
        break;
      }
      stops.push(active);
    }

    return { stops, completed: false, lostFocus, stalled, steps: maxSteps };
  } finally {
    await page.evaluate(
      ({ markers }) => {
        for (const name of markers) {
          for (const node of document.querySelectorAll(`[${name}]`)) {
            node.removeAttribute(name);
          }
        }
        delete (window as unknown as { __tabwalkSeq?: number }).__tabwalkSeq;
      },
      { markers: [EL_MARKER, FIRST_MARKER, PREV_MARKER] },
    );
  }
}

/** Every element carrying an explicit `tabindex` attribute, in DOM order. */
export async function collectTabindexEntries(page: Page): Promise<TabindexEntry[]> {
  return page.evaluate(() =>
    Array.from(document.querySelectorAll<HTMLElement>('[tabindex]')).map((el) => {
      const tag = el.tagName.toLowerCase();
      const id = el.id ? `#${el.id}` : '';
      const text = (el.getAttribute('aria-label') ?? el.textContent ?? '')
        .trim()
        .replace(/\s+/g, ' ');
      return {
        label: `${tag}${id}${text ? ` "${text.slice(0, 50)}"` : ''}`,
        tabIndex: el.tabIndex,
      };
    }),
  );
}
