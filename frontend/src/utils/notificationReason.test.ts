import { afterEach, expect, test } from 'vitest';
import i18n from '../i18n/config';
import { notificationReasonLabel } from './notificationReason';

afterEach(async () => {
  await i18n.changeLanguage('en');
});

// Issue #3737: the backend now returns a health-row reason class instead of a
// raw Go error, and the web UI translates it in every supported locale.
test.each([
  ['en', 'the service could not be reached'],
  ['de', 'der Dienst war nicht erreichbar'],
  ['es', 'no se pudo contactar con el servicio'],
  ['fr', 'le service est injoignable'],
  ['it', 'il servizio non è raggiungibile'],
])('translates the unreachable reason in %s', async (lang, expected) => {
  await i18n.changeLanguage(lang);
  expect(notificationReasonLabel(i18n.t, 'unreachable')).toBe(expected);
});

test('maps every backend reason class to its translated label, with HTTP status where applicable', async () => {
  await i18n.changeLanguage('en');
  expect(notificationReasonLabel(i18n.t, 'auth_rejected', 401)).toBe(
    'the service rejected the credentials (HTTP 401)',
  );
  expect(notificationReasonLabel(i18n.t, 'endpoint_not_found', 404)).toBe(
    'the address no longer exists (HTTP 404)',
  );
  expect(notificationReasonLabel(i18n.t, 'rate_limited')).toBe(
    'the service is rate limiting requests',
  );
  expect(notificationReasonLabel(i18n.t, 'provider_unavailable', 503)).toBe(
    'the service had an error (HTTP 503)',
  );
  expect(notificationReasonLabel(i18n.t, 'request_rejected', 400)).toBe(
    'the service rejected the request (HTTP 400)',
  );
  expect(notificationReasonLabel(i18n.t, 'unreachable')).toBe('the service could not be reached');
  expect(notificationReasonLabel(i18n.t, 'blocked_address')).toBe(
    "the address is blocked by this server's outbound policy",
  );
  expect(notificationReasonLabel(i18n.t, 'not_configured')).toBe(
    'the channel is not fully configured',
  );
  expect(notificationReasonLabel(i18n.t, 'unknown')).toBe('an unexpected error');
  expect(notificationReasonLabel(i18n.t, 'brand_new_class')).toBe('an unexpected error');
  expect(notificationReasonLabel(i18n.t, undefined)).toBe('an unexpected error');
});
