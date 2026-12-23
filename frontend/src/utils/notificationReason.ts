import type { TFunction } from 'i18next';

// One literal key per reason class the backend notification-health and
// test/re-enable responses can return, so the key-usage scan sees each. An
// unrecognised class (a newer server) falls back to the generic text rather
// than rendering a raw key or server error.
export function notificationReasonLabel(
  t: TFunction,
  reason: string | undefined,
  status?: number,
): string {
  switch (reason) {
    case 'auth_rejected':
      return t('notifications.health.reasons.auth_rejected', { status });
    case 'endpoint_not_found':
      return t('notifications.health.reasons.endpoint_not_found', { status });
    case 'rate_limited':
      return t('notifications.health.reasons.rate_limited');
    case 'provider_unavailable':
      return t('notifications.health.reasons.provider_unavailable', { status });
    case 'request_rejected':
      return t('notifications.health.reasons.request_rejected', { status });
    case 'unreachable':
      return t('notifications.health.reasons.unreachable');
    case 'blocked_address':
      return t('notifications.health.reasons.blocked_address');
    case 'not_configured':
      return t('notifications.health.reasons.not_configured');
    default:
      return t('notifications.health.reasons.unknown');
  }
}
