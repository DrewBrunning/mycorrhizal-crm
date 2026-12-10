// The post-login passkey offer (maintainer spec for passwordless sign-in):
// a password (or password + code) sign-in queues it, the app shell shows it
// once, and the user can dismiss it for now or for good.
//
// The queue flag lives in sessionStorage (this tab's sign-in only). The
// "don't ask again" choice is a per-account localStorage preference. Both
// accessors swallow storage errors: a private window or blocked storage just
// means no offer.

const PENDING_KEY = 'mycorrhizal:passkey-offer-pending';
const DISMISSED_PREFIX = 'mycorrhizal:passkey-offer-dismissed:';

/** Queue the offer for the shell to show after this sign-in. */
export function requestPasskeyOffer(): void {
  try {
    sessionStorage.setItem(PENDING_KEY, '1');
  } catch {
    // Storage blocked: no offer this time.
  }
}

/** Whether an offer is queued (does not consume it). */
export function isPasskeyOfferPending(): boolean {
  try {
    return sessionStorage.getItem(PENDING_KEY) === '1';
  } catch {
    return false;
  }
}

/** Take the queued offer: true at most once per sign-in. */
export function consumePasskeyOffer(): boolean {
  const pending = isPasskeyOfferPending();
  try {
    sessionStorage.removeItem(PENDING_KEY);
  } catch {
    // Nothing to clear.
  }
  return pending;
}

function currentUserId(): string | null {
  try {
    const raw = localStorage.getItem('user_info');
    if (!raw) return null;
    const id = (JSON.parse(raw) as { user_id?: unknown }).user_id;
    return typeof id === 'number' || typeof id === 'string' ? String(id) : null;
  } catch {
    return null;
  }
}

/** Whether the signed-in account chose "Don't ask again". */
export function isPasskeyOfferDismissed(): boolean {
  const id = currentUserId();
  if (id === null) return false;
  try {
    return localStorage.getItem(DISMISSED_PREFIX + id) === '1';
  } catch {
    return false;
  }
}

/** Remember "Don't ask again" for the signed-in account. */
export function dismissPasskeyOfferForGood(): void {
  const id = currentUserId();
  if (id === null) return;
  try {
    localStorage.setItem(DISMISSED_PREFIX + id, '1');
  } catch {
    // Storage blocked: the offer may return next sign-in.
  }
}
