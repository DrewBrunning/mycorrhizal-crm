---
title: Notifications
parent: Using Mycorrhizal
nav_order: 7
---

# Notifications

Reminders can reach you through four channels. Email is configured on the server; ntfy, Gotify and browser push are configured per user, under **Settings → Tracking & Notifications**, because each user has their own topic, token and devices. For who owns what when a channel breaks, how to recognize a failure, and how to diagnose it, see [Integrations: ownership, diagnostics, and what breaks](integration-ownership.html).

| Channel | Configured where | What you need |
|---|---|---|
| Email | Server, in `.env` | A [Resend](https://resend.com) API key, or SMTP host and credentials |
| ntfy | Per user, in the app | Your ntfy server URL, a topic, and optionally an access token |
| Gotify | Per user, in the app | Your Gotify server URL and an application token |
| Browser push | Per user, in the app | Nothing — but the app must be served over HTTPS |

All enabled channels deliver in the same daily run, at `REMINDER_TIME` in `REMINDER_TIMEZONE`. Those two settings are **server-wide and there is exactly one such clock**: every user on the deployment is scheduled against the operator's zone, and there is no per-user timezone (per-user zones would be a new feature, not a current option). A deployment serving people in several timezones should expect all of them to be woken on the operator's clock.

Two consequences are worth knowing up front:

- **DST** — the daily run fires once per local wall-clock time in `REMINDER_TIMEZONE`. If `REMINDER_TIME` lands in a spring-forward skipped hour it still runs once (normalized to the first valid time after the transition); if it lands in a fall-back repeated hour it runs once, on the earlier pass. It is never skipped and never doubled; a run the server was down for is recovered at next start (see ADR 0011). These rules are pinned in [ADR 0015](adrs/0015-temporal-semantics.md).
- **"Today" follows that same zone.** A birthday or a due reminder is "today" when the calendar day in `REMINDER_TIMEZONE` says so — including a 29-Feb birthday, which is celebrated on **1 March** in a non-leap year (a real decision, not a bug: see [ADR 0015](adrs/0015-temporal-semantics.md)). The one exception is on-screen lists: the dashboard, upcoming occasions, birthdays, and upcoming reminders accept an optional `tz` (the viewer's IANA zone) so "today" there follows the viewer; reminders, emails, and calendar feeds never do.

## Email

Set either the Resend or the SMTP variables in your `.env` — or both, in which case every email is sent through both. See [Getting Started → Environment variables](getting-started.html#environment-variables).

Email behaves differently from the other three channels in two ways worth knowing:

- **It is opt-in per reminder.** A reminder only produces an email if **Send email notification** is ticked on that reminder. The other channels are all-or-nothing per user: once enabled, they deliver every due reminder.
- **It is a daily digest, and it carries birthdays.** All of a day's reminders arrive in one message, and birthdays falling today are included (for the contacts your [birthday filter](settings.html#birthday-reminders-birthday-filter) lists). The other channels send one message per reminder and **do not** include birthdays — if birthday notifications matter to you, keep email on.

Sending email also requires a valid email address on your account.

## ntfy

Enter your ntfy server's base URL (for example `https://ntfy.sh`, or your own instance) and the topic to publish to, then turn on **Send reminders via ntfy**. If your server requires authentication to publish, also paste an ntfy access token into **ntfy access token**; it is stored encrypted and sent as a `Bearer` credential. Leave the field empty to keep a stored token, or use **Remove token** and save to clear it.

Subscribe to the same topic in the ntfy app or web UI to receive the messages. Note that on a public server such as ntfy.sh, anyone who knows the topic name can read it — choose an unguessable topic, or self-host.

## Gotify

Enter your Gotify server's base URL and an application token, then turn on **Send reminders via Gotify**. Create the token in your Gotify instance under **Apps**.

The token is stored encrypted, using a key derived from `JWT_SECRET_KEY`, and is never returned by the API. The field shows whether a token is already stored; leave it empty when saving to keep the existing one.

Because the key is derived from `JWT_SECRET_KEY`, changing that variable invalidates every stored Gotify token — along with calendar passwords and Immich API keys. They have to be re-entered.

## Browser push

Open **Settings → Tracking & Notifications**, turn on **Send reminders via browser push**, and click **Enable browser notifications**. Your browser asks for notification permission, and the browser is added to the registered device list. Repeat on each device you want notified; remove a device from the same list.

**This requires HTTPS.** Push notifications are delivered to a service worker, and browsers refuse to register a service worker on a plain-HTTP origin. `localhost` is exempt, so local testing works, but a LAN deployment reached over `http://` cannot register a device. The other three channels have no such requirement.

There is nothing to configure on the server. The VAPID keypair that identifies this instance to the browsers' push services is generated once, on first use, and stored in the database.

A registration can lapse — if you clear site data, or the browser's push service drops the subscription, that device stops receiving notifications and is removed from the list automatically the next time a delivery fails. Re-enable it from the same screen.

## Mobile push (Android)

Android reminders can arrive through Firebase Cloud Messaging (FCM), with the app's background polling as a fallback. To let the server deliver to Android devices, set `FCM_SERVICE_ACCOUNT_FILE` to the path of a Firebase service-account JSON (`project_id`, `client_email`, `private_key`). The app registers its device token through `POST /api/v1/notifications/devices` with `client: "fcm"`. Without that file, registrations are stored but inert, and the admin notification health reports them as undeliverable.

Registering a device is not enough on its own: the account-wide push switch must also be on. It is **Send reminders by push** under **Notification Channels** on Android, and **Send reminders via browser push** under **Settings → Tracking & Notifications** on the web. It is off by default, is never turned on automatically, and applies to every browser and phone registered for push.

## iOS push and APNs relay

The server does not host an APNs relay, and the project does not own an Apple developer account. It can still deliver to iOS devices through an **operator-run relay** that holds the Apple credentials and forwards to APNs:

- Set `APNS_RELAY_URL` to an absolute HTTPS URL. Optionally set `APNS_RELAY_TOKEN`, which is sent as `Authorization: Bearer <token>`; it is never logged or returned by the API.
- For each reminder the server `POST`s JSON with `Content-Type: application/json` to that URL:

  ```json
  {"token":"<device token>","title":"<title>","body":"<body>","data":{"type":"reminder","reminder_id":"42","due_at":"2026-12-21T06:00:00Z","deep_link":"mycorrhizal://contacts/7"}}
  ```

  `data` is the same reminder payload FCM uses (`type`, `reminder_id`, canonical UTC `due_at`, and `deep_link` when the reminder has a contact). Test notifications omit `data`.
- A `410 Gone` response means the device token is stale: the relay must answer `410` when Apple reports the token as unregistered, and the server then deletes that registration and its health row. Any other non-2xx response, including `404`, is an ordinary failed delivery: it is recorded as failed, the reminder stays due for the next run, and the registration is kept.
- With `WEBHOOK_BLOCK_PRIVATE_URLS=true`, the relay URL is subject to the same private-address guard as ntfy, Gotify and webhooks.
- When `APNS_RELAY_URL` is unset, `POST /api/v1/notifications/devices` still accepts and stores `client: "apns"`, but nothing is delivered to it. Admin notification health (`GET /api/v1/admin/notification-health`) reports `apns_configured: false` and counts those registrations in `undeliverable_device_count`.

The relay receives the device token and reminder title/body/data, so point it only at a relay you trust. For iOS without a relay, use Web Push from an installed PWA (iOS 16.4 and later), local notifications scheduled by the app, ntfy or Gotify, or polling instead. See the [third-party clients guide](development/third-party-clients.html#4-push-and-reminders-on-ios) for the client-facing details.

## Delivery health

**Settings → Tracking & Notifications → Delivery health** (web and Android) shows, for every channel you have set up and for each browser or mobile push device, whether reminders are actually arriving: the last successful delivery, the last failure, how many daily runs in a row have failed, and why.

- **Working** — the last delivery went out, or fewer than three runs in a row have failed.
- **Failing** — three or more daily runs in a row failed. The reason is one of: the service rejected the credentials, the address no longer exists, the service is rate limiting or erroring, the request was rejected, the service could not be reached, the address is blocked by the server's outbound policy, or the channel is not fully configured. One run counts once however many reminders it carried, and one success resets the count.
- **Disabled** — the channel was switched off after repeated failures (see below). Reminders are no longer sent through it until you press **Re-enable**, which clears the state and sends a test notification right away; a failing test is reported with the same translated reason class as the health row and starts a fresh count.

Fixing a channel's settings also brings it back. Saving a new ntfy URL, topic or token, or a new Gotify URL or token, clears that channel's failure count and any automatic disable, so reminders resume without a separate **Re-enable**.

Only counters and the failure *class* are stored — never a token, topic, push endpoint, address or message body.

### Automatic disabling (`NOTIFICATION_AUTO_DISABLE`)

An operator can let the server switch a channel off after **10 consecutive failed delivery runs**. It is **off by default**: with it off, health is still recorded and shown, but nothing is ever disabled. A browser/mobile push device is disabled on its own; the push channel as a whole counts as disabled only when every device is. Email is never disabled while it is your only usable channel — it stays on and the screen warns you instead. Turning the flag back off resumes every disabled channel on the next run. Enable it only once your web and Android clients are both updated, so users can see the disabled state and re-enable.

### Email bounces and complaints

**Not available for any provider.** Resend reports bounces and complaints through signed webhooks, and SMTP reports them as later asynchronous bounce mail; consuming either would need an inbound endpoint this server does not expose. The health view therefore covers what the send call itself reports — a rejected or unreachable send — and the screen says so. A message accepted by the provider and bounced later is not seen.

### History retention

Each delivery attempt is also recorded (status and a bounded error, no message body) and purged after `NOTIFICATION_DELIVERY_RETENTION_DAYS` (default 90; `0` keeps it forever). A "sent" record of a reminder that is still open is kept regardless of age, because it is what prevents the reminder being sent again.

## Testing a channel

Each configured channel has a **Send test notification** button. It delivers immediately, without waiting for the daily run and without touching reminder delivery state, and on failure shows a translated reason class (the same vocabulary as Delivery health) rather than failing quietly — which is the fastest way to find a wrong URL, a bad token, or a blocked address. The server's raw network diagnostic stays in the server log.

## Private addresses and `WEBHOOK_BLOCK_PRIVATE_URLS`

Self-hosted ntfy and Gotify instances usually live on a private address (`http://gotify:8080`, a LAN IP, a Docker service name). Since the server itself makes these requests, posting to user-supplied URLs on internal addresses is an SSRF risk on a shared instance — so it is governed by one setting:

- `WEBHOOK_BLOCK_PRIVATE_URLS=false` (the default) lets the server reach private addresses. Correct for a personal, self-hosted setup.
- `WEBHOOK_BLOCK_PRIVATE_URLS=true` blocks them. Set this on a multi-tenant or cloud deployment, where you do not control who can enter a URL.

The same setting also governs outgoing webhooks and the operator-configured APNs relay. The settings screen warns when a URL you have typed looks like a private address, so a blocked target shows up while you are configuring it rather than as silence at 06:00.

## When notifications do not arrive

- **Nothing at all, on any channel.** Check `REMINDER_TIME` and `REMINDER_TIMEZONE` — the run happens once a day at that time, in that timezone, and the default is `06:00 UTC`, which may be the middle of your night.
- **Email only.** Confirm your account has an email address, and that the reminder has **Send email notification** ticked. Reminders do not email by default.
- **ntfy or Gotify only.** Use **Send test notification** — it shows the translated reason class. A private-address target with `WEBHOOK_BLOCK_PRIVATE_URLS=true` is the common one (shown as blocked by the server's outbound policy).
- **Browser push only.** Confirm the site is served over HTTPS, that the browser's notification permission is granted, and that the device still appears in the registered list.
- **Birthdays specifically.** Only email carries birthdays. The other channels send reminders only. Also check **Settings → Tracking & Notifications → Birthday reminders**: a contact left out by the [birthday filter](settings.html#birthday-reminders-birthday-filter) is not in the email or the `birthday.occurred` webhook.
