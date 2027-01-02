# Changelog

All notable changes to Mycorrhizal CRM are documented here. This changelog is written for people who
use or self-host the app, not for developers; the
[GitHub Releases](https://github.com/DrewBrunning/mycorrhizal-crm/releases) and the commit history
keep the full technical record.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/).

## [Unreleased]

> **Upgrade**
> - **Take a backup first.** Migrations 000107 to 000111 run automatically on first start and keep your existing contacts and records. They allow Apple push devices, add four gaming link types, saved contact views, a "your contact was created" flag and a link between sessions and biometric sign-in.
> - **One-time re-sort:** contacts are re-ordered so accented names sort alphabetically. Nothing visible in the names changes and connected CardDAV clients do not refetch them.
> - **Upgrade the server before the Android app.** Some new Android features are hidden against an older server.
> - **Breaking for API clients (security exception under MAINT-02, no deprecation window):** creating a reminder now ignores server-managed fields such as `ID`, timestamps, `completed`, `email_sent` and `last_sent`; only the six editable fields are read. A script that creates reminders already completed now creates open ones, which can notify ([#4064](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4064)).
> - **Behaviour changes to check:** retired custom fields no longer appear in contact details, CardDAV or MCP (restoring the field brings the values back), and adding a relationship that already exists in the other direction is refused.
> - **Notification URLs:** redirects are no longer followed. Set ntfy and Gotify URLs to the final address; one that relies on an `http` to `https` redirect will start failing.
> - **Single sign-on accounts:** password reset can no longer give them a password. An account that already gained one this way keeps it; an admin can reset it but not remove it.
> - **Sign out old sessions yourself:** revoking a session now turns off that device's biometric sign-in, but sessions from before the upgrade are not linked. Until the phone has the 1.10.0 app and signs in again, revoke its device grant directly.
> - **vCard and CardDAV links:** profiles and chat handles are now exported as links from your link types. A CardDAV client that echoes a card writes the new link back to the contact once.
> - **Optional settings:** `APNS_RELAY_URL` and `APNS_RELAY_TOKEN` enable Apple push through a relay you run. If you lowered `IDEMPOTENCY_KEY_RETENTION_HOURS` below a few hours, Android will ask users more often what to do with an uncertain save.
> - **Saved contact views are not part of an account bundle.** They do not move with it.
> - **Check older merge notes and imports** if you keep private or secret custom fields ([#4373](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4373), [#4409](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4409), [#4410](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4410)).
> - **Rolling back:** stop 1.10.0, deploy the earlier version and restore the backup taken before the upgrade. Anything written since is lost.

### Added

- **Notes and activities work without a connection on Android:** they are kept and sent later, and unsent or dropped items are listed instead of disappearing ([#4328](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4328), [#4329](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4329)).
- **Read notes, occasions and gifts offline on Android** ([#3361](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3361)).
- **Dutch**, on both apps and in emails, notifications, calendar entries and feeds ([#3750](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3750)).
- **Saved contact-list views** on the web ([#3835](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3835)).
- **Apply a household's address to its members**, with a preview, a result for each person and a confirmation for private or secret addresses ([#3851](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3851), [#3852](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3852), [#3853](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3853)).
- **Link types:** editable on Android, suggested in the contact form, shown with their service icon on contact pages, and new defaults for Steam, Xbox, PlayStation and Nintendo Switch ([#3874](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3874), [#3875](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3875), [#3876](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3876), [#3881](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3881)).
- **More in Android Settings:** account-password sync sign-in, active sessions, your own contact, account deletion, birthday and CardDAV scope, CardDAV contact sync, private Atom feeds, system status and a push switch ([#3895](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3895), [#3896](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3896), [#3897](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3897), [#3898](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3898), [#3899](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3899), [#3900](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3900), [#3901](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3901), [#3902](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3902), [#3903](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3903), [#4412](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4412)).
- **Pet birthdays** on the web dashboard ([#3839](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3839)).
- **Contacts and Groups switchers** on the web: List / Network / Map, and Circles / Tags / Households ([#3844](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3844), [#3845](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3845)).
- **AI assistants can list your contacts** with a read-only `list_contacts` tool ([#3838](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3838)).
- **Single sign-on for third-party native apps**, with a client guide ([#3840](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3840)).
- **Apple push reminders** through an optional relay you run ([#3905](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3905)).
- **Run it on your own computer** with Docker, without a server ([#4391](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4391)).
- **The CardDAV scope preview counts the contacts that would be removed** ([#3988](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3988)).

### Changed

- **Settings on the web is grouped like Android:** Account, Appearance, Privacy & security, Contacts & fields, Tracking & notifications, Integrations, Administration and About. Sharing, Organisations, Audit log and Data moved to the sidebar ([#3877](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3877)).
- **Online-service handles and link types behave the same on both apps:** the editors preview where a handle links and warn when it will not, link types use a shared icon list, and exported vCards contain real links ([#3872](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3872), [#3873](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3873), [#3884](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3884), [#3886](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3886), [#3889](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3889), [#3904](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3904)).
- **English uses British spelling** and consistent capitalisation across both apps ([#3829](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3829), [#4385](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4385)).
- **Android:** a single server picker on the sign-in screen, better protected password and secret fields, and a warning with an offer to send before sign-out, server change or account deletion would lose unsent items ([#3866](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3866), [#4326](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4326), [#4553](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4553)).
- **Apple devices without a configured relay are reported as undeliverable** in notification health ([#3843](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3843)).

### Removed

- **Android Settings no longer lists Organisations, places & pets;** open them from the navigation drawer ([#3894](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3894)).

### Fixed

- **Data loss when merging and importing:** hobbies, notes, keywords, pronouns, dates, media, extra card fields, social profiles, chat usernames, address details and organisation departments are kept, and anything that cannot be carried over is reported ([#3942](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3942), [#3946](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3946), [#4091](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4091), [#4092](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4092), [#4374](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4374), [#4415](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4415), [#4424](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4424), [#4444](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4444), [#4446](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4446), [#4455](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4455)).
- **Data loss when editing:** custom fields are no longer deleted by saving before they loaded, a second note no longer replaces the first, and failed loads no longer let you save defaults over your notification or field settings ([#4111](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4111), [#4112](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4112), [#4115](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4115), [#4116](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4116), [#4123](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4123), [#4126](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4126), [#4178](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4178), [#4181](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4181), [#4192](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4192), [#4207](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4207), [#4208](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4208), [#4372](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4372), [#4376](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4376)).
- **Account bundles and on-device data** say what was left behind, importing again adds what is new, and waiting calls and texts are not lost ([#4336](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4336), [#4337](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4337), [#4339](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4339), [#4340](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4340)).
- **Android offline queue:** no repeated or misdirected calls, texts, notes or activities, and no crashes or stuck items ([#4316](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4316), [#4330](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4330), [#4414](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4414), [#4416](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4416), [#4417](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4417), [#4418](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4418), [#4421](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4421), [#4422](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4422), [#4423](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4423)).
- **Android stays current:** slow or late replies no longer undo newer changes, stars or search results, and lists, dashboard and offline copies refresh ([#4034](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4034), [#4166](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4166), [#4180](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4180), [#4186](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4186), [#4187](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4187), [#4188](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4188), [#4191](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4191), [#4194](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4194), [#4196](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4196), [#4197](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4197), [#4198](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4198), [#4199](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4199), [#4313](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4313), [#4425](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4425), [#4426](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4426), [#4611](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4611)).
- **Android sign-in, sign-out, servers and app lock** no longer hang, forget settings or leave the previous account's screens ([#3896](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3896), [#4026](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4026), [#4029](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4029), [#4030](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4030), [#4031](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4031), [#4032](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4032), [#4040](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4040), [#4176](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4176), [#4177](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4177), [#4190](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4190), [#4202](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4202), [#4284](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4284), [#4413](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4413), [#4585](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4585)).
- **Android screens and forms:** photos, imports, restores, webhooks, API tokens, device lists and passkeys now show errors, keep your input and finish what you confirmed ([#4036](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4036), [#4037](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4037), [#4038](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4038), [#4039](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4039), [#4179](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4179), [#4183](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4183), [#4184](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4184), [#4185](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4185), [#4193](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4193), [#4205](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4205), [#4206](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4206), [#4209](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4209), [#4210](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4210), [#4211](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4211), [#4212](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4212), [#4213](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4213), [#4377](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4377), [#4378](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4378), [#4411](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4411), [#4419](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4419), [#4428](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4428), [#4429](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4429), [#4430](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4430), [#4431](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4431), [#4432](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4432), [#4433](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4433), [#4434](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4434), [#4449](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4449), [#4457](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4457), [#4530](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4530)).
- **Android notifications** no longer replace each other, open the right place and keep every tracked call ([#4200](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4200), [#4201](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4201), [#4203](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4203)).
- **Accessibility:** clearer screen reader support and larger touch targets on Android, a keyboard focus ring on every Android control, and kept keyboard focus after actions on the web ([#3108](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3108), [#3908](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3908), [#4015](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4015), [#4016](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4016), [#4017](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4017), [#4018](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4018), [#4023](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4023), [#4141](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4141), [#4153](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4153), [#4383](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4383), [#4384](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4384), [#4386](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4386), [#4453](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4453), [#4511](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4511), [#4567](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4567), [#4579](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4579), [#4599](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4599), [#4600](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4600), [#4601](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4601), [#4603](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4603)).
- **Large text, themes and languages:** Android screens no longer clip labels or hide details, and field names, dates, times, errors and crash screens follow your language and format settings ([#3871](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3871), [#3945](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3945), [#4042](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4042), [#4101](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4101), [#4140](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4140), [#4151](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4151), [#4238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4238), [#4385](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4385), [#4427](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4427), [#4438](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4438), [#4442](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4442), [#4451](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4451), [#4452](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4452), [#4458](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4458), [#4602](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4602), [#4604](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4604), [#4605](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4605)).
- **Web pages no longer show stale, missing or wrong data** after a failed or slow load, a save, a merge or an account switch ([#3891](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3891), [#3893](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3893), [#3987](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3987), [#3989](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3989), [#3990](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3990), [#4024](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4024), [#4027](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4027), [#4035](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4035), [#4113](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4113), [#4114](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4114), [#4117](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4117), [#4118](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4118), [#4119](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4119), [#4120](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4120), [#4121](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4121), [#4122](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4122), [#4124](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4124), [#4125](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4125), [#4127](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4127), [#4128](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4128), [#4129](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4129), [#4130](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4130), [#4131](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4131), [#4132](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4132), [#4133](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4133), [#4135](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4135), [#4139](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4139), [#4142](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4142), [#4143](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4143), [#4144](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4144), [#4146](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4146), [#4147](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4147), [#4148](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4148) and others).
- **Long lists are loaded in full** instead of stopping at the first page ([#4491](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4491), [#4531](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4531), [#4607](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4607), [#4610](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4610)).
- **Dates and reminders:** no more drifting days, wrong month ends, impossible dates or empty reminder emails, and archived contacts stay out of reminders and gift lists ([#4080](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4080), [#4081](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4081), [#4082](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4082), [#4134](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4134), [#4145](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4145), [#4445](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4445), [#4454](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4454), [#4588](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4588)).
- **Sync, export and API:** CardDAV protects contact identifiers and picks up custom-field, link type and tag changes, vCard export keeps every handle, CSV export includes every field, and deletes with an outdated `If-Match` are refused ([#3883](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3883), [#3922](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3922), [#4073](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4073), [#4083](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4083), [#4088](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4088), [#4090](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4090), [#4093](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4093), [#4094](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4094), [#4096](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4096), [#4097](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4097), [#4100](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4100), [#4586](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4586), [#4587](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4587), [#4612](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4612)).
- **Server:** it no longer fails to start because of a deleted contact, failed jobs are reported, password-reset emails arrive, and attachments up to 25 MB upload ([#4066](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4066), [#4078](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4078), [#4098](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4098), [#4099](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4099), [#4102](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4102), [#4103](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4103), [#4106](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4106), [#4307](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4307), [#4456](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4456)).
- **Accounts:** single sign-on accounts can delete themselves and no longer see a password option, and features your server has turned off are hidden ([#4028](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4028), [#4051](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4051), [#4237](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4237), [#4239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4239), [#4390](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4390), [#4435](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4435), [#3970](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3970), [#4448](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4448), [#4450](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4450)).
- **Other:** accented names sort alphabetically, suggested households never copy a private address or offer one that cannot be applied, social aliases such as Twitter and IG link, duplicate relationships are refused, and Android app sessions are named ([#3836](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3836), [#3850](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3850), [#3867](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3867), [#3869](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3869), [#3944](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3944), [#4025](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4025), [#4077](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4077), [#4087](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4087)).

### Security

- **Upgrade promptly:** this release fixes ways to reach data that should not be reachable.
- **Reminders:** a crafted request can no longer attach to another account's contact or change server-managed fields ([#4063](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4063), [#4064](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4064)).
- **Passwords and recovery:** single sign-on accounts cannot gain a password by reset, admin resets cancel older reset links and revoke standing sign-ins together, and only one of two simultaneous first registrations becomes administrator ([#4065](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4065), [#4067](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4067), [#4068](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4068), [#4071](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4071), [#4375](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4375)).
- **Sign-in:** passkey-only accounts need a passkey or recovery code for sensitive actions, single sign-on codes and one-time codes are sent and accepted once, and renaming an account cannot redirect a session ([#4069](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4069), [#4070](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4070), [#4072](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4072), [#4182](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4182)).
- **Revoking a session also turns off biometric sign-in** on that device ([#4021](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4021), [#4049](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4049)).
- **Account and server switching:** one account's data, drafts or credentials no longer reach another account or server, on the web or Android ([#4150](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4150), [#4169](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4169), [#4170](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4170), [#4171](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4171), [#4172](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4172), [#4173](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4173), [#4174](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4174), [#4175](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4175), [#4204](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4204), [#4283](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4283)).
- **Private and secret data stays private** in merged addresses, merge notes, imports, backups, images and avatars ([#4076](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4076), [#4084](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4084), [#4085](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4085), [#4086](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4086), [#4089](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4089), [#4095](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4095), [#4373](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4373), [#4409](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4409), [#4410](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4410)).
- **Notification redirects no longer forward stored credentials** ([#4079](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4079)).

## [1.9.3] - 2026-12-26

> **Upgrade**
> - **No database migrations and no breaking changes.** Take a backup first, as for any upgrade.
> - **Android app lock:** if the app has been rejecting your PIN or biometric unlock, updating fixes it on the next unlock. Nothing needs resetting.
> - **One small Android feature ships in this patch release:** buttons and a swipe action for adding activities.

### Added

- **Add activities directly from Android's dashboard, contact page and Activities list** ([#3831](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3831)): swipe a dashboard contact card or use the contact header's add-activity button to open a preselected form, pick New activity from the dashboard + menu, and create activities from the Activities page.

### Fixed

- **Android app lock accepts your PIN again** ([#4222](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4222)): app lock and biometric sign-in no longer fail every time after the app is restarted.
- **Android logs calls again** ([#4223](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4223)): automatic call logging failed every time it read the phone's call history.
- **Android tracking switches show their real state** ([#4224](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4224)): "Log calls" and similar switches could look off straight after you allowed the permission.
- **Android store listing mentions map tiles** ([#4225](https://github.com/DrewBrunning/mycorrhizal-crm/issues/4225)): it now says the Map screen loads tiles from a third-party provider, tiles.openfreemap.org unless your server sets another.
- **Adding an activity from a contact now always links that contact** ([#3939](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3939)): a contact outside the first page of a large contact list is loaded by id instead of saving the activity unlinked.

## [1.9.2] - 2026-12-22

> **Upgrade**
> - **No database migrations and no breaking changes.** Take a backup first, as for any upgrade.
> - **Using the bundled Docker Compose file?** Add the gallery-images volume so uploaded images persist across container re-creation: `IMAGES_PATH=./images` in `.env` and `- ${IMAGES_PATH:-./images}:/app/static/images` under the service's `volumes` in `docker-compose.yml`. Existing v1.9.1 deployments could not upload gallery images; if you used a local workaround and already have gallery files, move them into the new images directory.
> - Includes a base-image pin refresh (`busybox=1.37.0-r35` across architectures) so the multi-arch images build; no runtime change.

### Fixed

- **Gallery image uploads now work on a clean Docker install** ([#3956](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3956)): the container creates and owns its images directory, mounts it persistently by default, and the clean-install smoke test uploads a gallery image.

## [1.9.1] - 2026-12-17

> **Upgrade**
> - **No database migrations and no breaking changes.** Take a backup first, as for any upgrade.
> - **Using SSO with an authenticator app or a passkey?** Since v1.9.0 an SSO sign-in to such an account asks for that second factor unless your provider reports a multi-factor sign-in, and the Android app refuses it. If your provider already enforces strong sign-in and you accept relying on it, set the new `OIDC_TRUST_PROVIDER_MFA=true` (off by default; see the [configuration reference](docs/configuration-reference.md)). Those accounts are then only as strong as the provider's own sign-in, and the server logs a warning at start-up. Linking a provider to an account that has a second factor stays refused either way.
> - **A feature ships in this patch release:** the quick add-activity button (below) is new surface, approved by the maintainer as a one-off.
> - Includes dependency updates (backend, frontend and Android, including OkHttp 5 and a `semver` advisory fix).

### Added

- **Add an activity straight from a contact card or the contact header** ([#3809](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3809)): dashboard contact cards show a quick add-activity button (on hover or focus, always on touch screens), and the contact page header has one beside the favorite star, so you no longer scroll down to the timeline first.

### Fixed

- **Trust your SSO provider as the second factor** ([#3813](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3813)): since v1.9.0, SSO asks for your authenticator or passkey unless the provider reports multi-factor sign-in. Set `OIDC_TRUST_PROVIDER_MFA=true` to skip that for accounts already linked to the provider; email linking onto such accounts is still refused.

## [1.9.0] - 2026-12-16

> **Upgrade**
> - **Breaking for API clients (approved under MAINT-02, no deprecation window):**
>   - **Turning on passwordless sign-in needs your password** ([#3554](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3554)). Adding a passkey or enabling biometric sign-in now needs the current password, plus a two-factor code when two-factor is on; the only exception is the few minutes right after you sign in. API clients that enrolled with only a session must now send `current_password` (and `code`). The web and Android apps already do.
>   - **Deleting a custom field now retires it** ([#3344](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3344)). `DELETE /field-definitions/{id}` keeps the field's values and the key stays reserved, so creating a field with the same key returns 409 until you restore it (`POST /field-definitions/{id}/restore`). To delete a field and its values permanently, retire it, then call `DELETE /field-definitions/{id}/purge?confirm=<field key>`.
> - **Database migrations 000099 to 000106 run automatically on first start and keep every existing row.** Take a backup first, as for any upgrade; the server also writes its own pre-migration snapshot.
>   - 000099 rebuilds the audit-log table, keeping every row and hash, and adds the retired state for custom fields.
>   - 000100 adds a search index for custom-field values.
>   - 000101 to 000105 add notification delivery health, assistant call history, device sign-in, sync failure details and the birthday filter.
>   - 000106 marks the start of encrypting secret custom-field values.
> - **One-time startup jobs:**
>   - Contacts whose custom fields are synced as vCard properties are rewritten once, so CardDAV clients refetch them, and each one shows an automatic update in its history.
>   - Existing secret custom-field values are encrypted; what you see is unchanged.
> - **Audit-log tampering now stays visible across restarts:**
>   - Starting the server no longer re-hashes the audit log, so a break is logged and reported by the scheduled integrity check instead of being erased.
>   - Run `make audit-verify` to inspect a break, then `make audit-backfill` to repair it.
> - **New optional settings**, see the [configuration reference](docs/configuration-reference.md):
>   - `NOTIFICATION_DELIVERY_RETENTION_DAYS` (90; `0` keeps everything) purges old failed deliveries and the sent deliveries of completed reminders. It first runs on the first start after the upgrade, against your existing history, so set it to `0` beforehand to keep that history.
>   - `MCP_CALL_RETENTION_DAYS` (90; `0` keeps everything) does the same for assistant call history.
>   - `NOTIFICATION_AUTO_DISABLE` (off) pauses a channel that keeps failing.
> - **Building from source now needs Go 1.27.5.**
> - **Rolling back is not supported.** To return to v1.8.2:
>   - stop v1.9.0, deploy v1.8.2, then restore the automatic pre-migration snapshot and the photo and attachment directories;
>   - anything written while v1.9.0 ran is lost;
>   - v1.8.2 refuses to start on a v1.9.0 database.
> - **Upgrade the server first:** the Android app hides v1.9.0 features when connected to an older server and shows them once it is updated.

### Added

- **Export a contact as Markdown** ([#3154](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3154)): one readable document per person, in your language, with names, details, custom fields, relationships, timeline, reminders, gifts and attachment names; private and secret details are left out unless you ask for them, and assistants connected over MCP can fetch the same document (never with secret details).
- **See whether reminders are actually arriving** ([#3157](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3157), [#3359](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3359)): Settings → Notifications now shows each channel and push device as working, failing or disabled, with the last success, last failure and a translated reason. Servers can optionally switch off a channel after 10 failed runs in a row (`NOTIFICATION_AUTO_DISABLE`, off by default); Re-enable clears it and sends a test.
- **Search finds custom-field values** ([#3158](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3158)): searching for a detail you remember (a school, a diet, a date) now finds the contact or organisation/place/pet and names the field with a short excerpt. Private fields match by label only and only where private data is allowed; secret fields are never searchable.
- **Custom field type changes can migrate existing values** ([#3348](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3348)): a new preview/apply operation reports how many values would move or be dropped before creating the replacement field, applies atomically, and records an audit event.
- **Assistant activity** ([#3351](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3351), [#3354](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3354)): Settings now lists what AI assistants connected through MCP did with your account, with filters, masked per-call details and truncation notes, and the history is kept for a configurable retention window. API token screens also say whether an MCP token is read-only or can write.
- **AI assistants can create and update contacts, notes and activities over MCP** ([#3352](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3352), [#3353](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3353)): with a write-scoped token an assistant can add or update a contact, note or activity and set favourites. Retries never duplicate, stale updates are refused, hidden private and secret details are kept, nothing can be deleted, and each write is logged without its values.
- **Section labels in the menu** ([#3355](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3355), [#3356](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3356)): the sidebar and the phone menu now group pages under Daily, Explore, Plan & groups and Manage headings in all five languages. No page moved or was renamed.
- **Migrate custom field values to a new field from Settings** ([#3376](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3376)): when a type, multi-value or narrowing edit is refused, a "Migrate to a new field" action previews how many values would move or be dropped (with example record IDs, never the values), asks you to confirm, applies it atomically, and then offers to retire the old field.
- **Sign in a native app with a short code** ([#3440](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3440)): an app or tool using the standard OAuth device flow (RFC 8628) shows a code you approve at `/device` with your password (and 2FA code); it gets a revocable API token with the access it asked for.
- **Choose whose birthdays are reminded, by circle** ([#3441](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3441)): a new Birthday filter setting lists all contacts, only selected circles, or everyone except selected circles on the dashboard, in the daily email and in birthday webhooks. Left-out contacts keep their birthday on their card.
- **Paste a profile picture** ([#3442](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3442)): with the profile picture dialog open, paste a screenshot or copied image to go straight to cropping; pasting text, or into the URL field, works as before.

### Changed

- **The account menu is available at every width** ([#3289](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3289)): Settings, Data, Users, Send feedback and Logout now live in one menu on desktop, tablet and phone, and the standalone Logout button is gone.
- **Custom fields can be retired and restored** ([#3344](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3344)): deleting a field now keeps its values, permanent deletion requires an explicit purge, and type or constraint edits that would invalidate existing values are refused.
- **Retired custom fields disappear from contact views and exports** ([#3347](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3347)): retired fields no longer appear in contact cards, vCard/JSContact/CardDAV, shares or contact/entity CSV, and restoring a field brings its values back.
- **The web sidebar groups its destinations with dividers** ([#3355](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3355)): four visual sections make the flat navigation easier to scan, with no route, label or ordering change.
- **Menu and top bar match across screen sizes** ([#3356](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3356)): the phone and tablet menu lists the same pages in the same order and groups as the desktop sidebar, and the top-bar buttons are now at least 44 pixels so they are easier to tap.
- **Page titles and actions now share the `PageHeader` contract** ([#3357](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3357)): Dashboard, Occasions, Circles & Tags, Network, Settings, Map and Trash use the same title/action row, and Empty trash is a page action instead of a loose button.
- **Retired custom fields can be restored or deleted permanently from Settings** ([#3375](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3375), [#3346](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3346)): retiring a field hides it from forms and keeps its values; Delete permanently warns it cannot be undone and requires typing the field key, and refused edits explain how to create a new field.

### Deprecated

- **Unchanged from v1.7.0, still scheduled** ([#2887](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2887), [#2888](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2888)): the legacy `full`/`carddav` scope field on the API-token endpoints is removed, and webhooks stop sending private and secret addresses by default, in v2.0.0, not before 2027-02-25.
- **Unchanged from earlier releases:** the deprecated hobby preference category (v1.5.0) goes in v2.0.0 not before 2027-01-21, and the flat lockout 429 body (v1.6.0) not before 2027-02-04. The [deprecation register](docs/deprecations.md) has the details.

### Fixed

- **Link type reordering reports failures** ([#3333](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3333)): a failed move now shows the error instead of raising an uncaught page error.
- **Keyboard focus stays visible under the app bar** ([#3333](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3333)): Shift+Tab no longer occasionally leaves the focused control hidden behind the fixed app bar.
- **Retired custom fields keep their data when other fields change** ([#3345](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3345)): contact and entity edits, bulk updates, merges, imports and account-bundle restores no longer delete values belonging to a retired field, and the values return when the field is restored.
- **Custom field migrations keep every value they can** ([#3407](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3407)): changing a field between single- and multi-valued no longer drops all unmapped values, number values carry over to text fields as text, and value mappings can target individual entries of a multi-valued field.
- **Assistant activity edits no longer erase the description or location** ([#3408](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3408)): `update_activity` now keeps omitted text fields and clears them only when sent as an empty string.
- **Activity edits are all-or-nothing** ([#3409](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3409)): if saving an edited activity fails or conflicts with another change, the people linked to it are no longer left changed.
- **Editing a custom field checks existing values safely** ([#3410](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3410)): a value saved at the same moment as a field-definition edit can no longer slip past the check that every existing value still fits the new settings.
- **Android shows a fixed notification channel as healthy after saving** ([#3411](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3411), [#3740](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3740)): the delivery health card now refreshes right away instead of showing the old failing state until the screen is reopened.
- **Fixing a notification channel's settings brings it back** ([#3411](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3411)): saving a new ntfy URL, topic or token, or a new Gotify URL or token, now clears that channel's failure history and automatic disable, so reminders resume without a separate re-enable step.
- **Bulk actions respond on the first click** ([#3434](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3434)): focusing a control in the pinned search and bulk-action bar no longer scrolls the page under the pointer, which could swallow the click.
- **Address-book clients see that each contact can be edited** ([#3438](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3438)): the built-in CardDAV server now reports write access on every contact card and answers a saved change with 204, as the standard expects. This targets reports of macOS Contacts creating duplicates on edit, but it has not been confirmed with a Mac yet; please report whether duplicates still appear.
- **Yearless birthdays keep their month and day when synced with an iPhone** ([#3439](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3439)): a birthday without a year is now sent in the form iOS Contacts understands, so it is no longer rewritten to a bogus year-2 date on the next sync.
- **Deleting a user no longer raises a false tamper alert** ([#3444](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3444)): removing an account, by an admin or by the user, now re-links the audit log so the scheduled integrity check stays clean.
- **Two-way calendar sync no longer overwrites your remote events** ([#3445](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3445)): with two-way sync on, a local edit now changes only the title, description, location and time of the remote event, so recurring series, attendees and reminders are kept; recurring occurrences are not pushed.
- **Address-book sync no longer overwrites or resurrects cards on a conditional save** ([#3446](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3446)): a create-only request for a card that already exists, or an update of a card that is in Trash or gone, is now refused with 412 instead of overwriting or recreating the contact.
- **Address-book apps now refresh a contact when a relationship changes** ([#3447](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3447)): adding, confirming, reclassifying, retyping or removing a relationship now updates the synced card of both people, so synced apps pick up the change instead of keeping a stale card.
- **A CardDAV subscription recovers when the server forgets its sync token** ([#3448](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3448)): the address book is refetched in full instead of the subscription stopping with an authentication error.
- **Restored contacts keep their timeline order** ([#3449](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3449)): restoring a contact from Trash no longer rewrites the stored format of its activity and audit timestamps, so external activities, relationship history and cursor pagination still sort and range-filter correctly after an undo.
- **29 February birthdays count down correctly before a leap year** ([#3450](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3450)): from March of a non-leap year, the days until a 29 Feb birthday (and its date in upcoming occasions) now point at the real 29 February instead of 1 March, which was a day too late.
- **A CardDAV or CalDAV server that moves a subscription no longer breaks sync with a misleading error** ([#3451](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3451)): the subscription now stops and shows the address the server moved it to, so you can update the URL.
- **UTF-16 CSV and vCard files import correctly** ([#3452](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3452)): files saved as Unicode text by Outlook or Excel (UTF-16 with a byte-order mark) are now decoded instead of being read as garbled Windows-1252 text or rejected.
- **Queued calls and texts are no longer lost when your session expires** ([#3453](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3453)): on Android, call and SMS entries waiting to sync now stay on the phone when you are signed out because the session ran out, and sync once the same user signs back in. A different user signing in, or signing out yourself, still clears them.
- **Android stops retrying call and message log entries the server rejects** ([#3454](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3454)): an entry the server refuses for good, or that fails 20 times, no longer blocks the queue, and Settings > Tracking shows how many could not sync.
- **Android removes contacts deleted on the server even in large address books** ([#3454](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3454)): with more than 100 contacts, one deleted while the app was closed could stay in the offline list until the app data was cleared.
- **Android no longer shows a false conflict on its own saved edit** ([#3454](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3454)): a save that reached the server but lost its response is no longer replayed with a stale version, and cancelled requests stop retrying.
- **No more jumping on the contact page** ([#3455](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3455)): the Connections card now holds its space while it loads, so buttons below it such as Add Note no longer move just as you click them.
- **Scheduled jobs no longer fail silently or start twice** ([#3457](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3457)): a database error taking a job lock is now reported as a failed run, long jobs keep their lock so another instance cannot start them again, and the integrity check covers the custom-field search index.
- **Re-importing a CSV backup keeps "+" phone numbers and yearless birthdays intact** ([#3473](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3473)): the export's formula guard is no longer left as a stray apostrophe on re-import.
- **Saving a shared note now leaves the share screen** ([#3582](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3582)): after you save a note from the phone's share sheet, the app closes the note dialog and opens your notes instead of leaving you on an empty dialog; discarding a shared note also returns you to the dashboard reliably.
- **A new or edited reminder shows up in the list straight away** ([#3637](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3637)): on Android, going back from the reminder form to a contact's Reminders list now refreshes it instead of showing the old list until you pull to refresh.
- **Android search finds contacts by custom-field value** ([#3647](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3647)): a contact that matches only through a custom field now appears in the contact list, with the field name and an excerpt, instead of "No contacts match".
- **Android adapts v1.9 features to an older server** ([#3710](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3710)): on a v1.8 server, deleting a custom field warns that its values are removed instead of offering Retire, and the Markdown export options are hidden.
- **Approving a device sign-in no longer makes the passkey offer ask for your password** ([#3718](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3718)): signing in now gives the device approval and the passkey offer each their own one-time pass, so using one no longer uses up the other.
- **CardDAV refetches contacts after a projected custom field changes** ([#3733](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3733)): retiring, restoring, re-projecting, or changing the sensitivity of a `vcard:X-...` field definition now bumps the revision and ETag of every affected contact.
- **Android contact search chips count custom-field matches** ([#3734](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3734)): when a search finds a contact only through a custom field, the All, Favorites and Has contact info chips now include it and stay enabled instead of showing 0.
- **API token screens distinguish read-only from read-write access** ([#3735](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3735)): the token list and device approval screen now say whether API access can read only or read and write, and note when MCP write tools are available.
- **Excluded birthdays no longer show in Upcoming Occasions** ([#3736](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3736)): the birthday filter now applies to the dashboard's Upcoming Occasions list too, while anniversaries and other occasions stay listed.
- **A failed notification test no longer shows a raw network error** ([#3737](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3737)): Re-enable and Send test notification now show a translated reason on web and Android, keeping server network details in the server log.
- **Custom-field migration counts read correctly for a single value** ([#3738](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3738)): the confirmation, preview, result, and toast now use singular wording when one value is involved.
- **The device sign-in page shows its name in the browser tab** ([#3739](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3739)): the title stays "Sign in a device" through the code, approval and confirmation steps, so the page is easier to identify and announce to screen readers.
- **Android explains when a changed notification server needs its token re-entered** ([#3741](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3741)): changing an ntfy or Gotify URL now prompts for the token and moves the error to the token field.
- **Assistant activity explains why a call was refused** ([#3742](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3742)): known reason codes now show translated explanations, including that a read-only token needs write access, instead of the raw code.
- **Audit log tampering stays detectable across restarts** ([#3744](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3744)): starting the server and deleting old audit rows or a user no longer silently erase a broken audit chain; the break is reported until you repair it.
- **Android dashboard refreshes after switching servers** ([#3745](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3745)): the Dashboard clears the previous account's contacts, favorites, birthdays and reminders and reloads from the newly selected server.
- **Android login only offers single sign-on when the server supports it** ([#3747](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3747)): servers without SSO now explain why the option is disabled instead of opening a browser 404 page.
- **A device sign-in link keeps its code through login** ([#3748](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3748)): after signing in, the browser returns to the device approval page with the code filled in, including through two-factor and passkey or single sign-on login.

### Security

- **Turning two-factor authentication on or off now fails safely** ([#3458](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3458)): if signing out your other sessions and remembered devices fails, the change is undone and an error is shown instead of leaving 2FA changed with old sessions still signed in.
- **Photos whose location data cannot be removed are now refused** ([#3458](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3458)): attaching a damaged JPEG that still carries camera and GPS (EXIF) data now fails with a clear message instead of storing the location data. Re-saving or re-exporting the image fixes it.
- **CSV exports neutralize formula cells that begin with whitespace or a fullwidth equals sign** ([#3473](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3473)): spreadsheets treat both as the start of a formula, so the text marker is now applied before the file is opened.
- **Turning on passwordless sign-in asks you to confirm it's you** ([#3554](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3554)): adding a passkey or enabling biometric sign-in needs your password, plus a 2FA code if 2FA is on. Right after signing in, the web app offers a passkey once.
- **Secret custom-field values are now encrypted at rest** ([#3728](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3728)): existing secret values are encrypted automatically on upgrade, while CSV and account-bundle backups still export them as plaintext.
- **Assistant (MCP) contact reads withhold private and secret custom-field values** ([GHSA-xq98-q9mm-338p](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-xq98-q9mm-338p)): these values are now returned only when the assistant explicitly asks for sensitive data. Affected 1.4.0 to 1.8.2.
- **Notification access tokens are no longer sent to a new server** ([GHSA-vc54-fx27-hrjw](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-vc54-fx27-hrjw)): changing an ntfy or Gotify server to a different host now asks you to re-enter the token.
- **Synced cards no longer keep copies of relationships, hobbies and custom fields** ([GHSA-vc54-fx27-hrjw](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-vc54-fx27-hrjw)): saving a card back from a sync client no longer stores them, and existing copies are removed on upgrade. Sync clients refetch affected cards once.
- **Single sign-on no longer skips two-factor authentication** ([GHSA-vc54-fx27-hrjw](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-vc54-fx27-hrjw)): accounts with an authenticator app or passkey need a multi-factor sign-in from the provider or the usual second step, and email matching never links a provider to them.
- **Outbound connections refuse more non-public address ranges** ([GHSA-vc54-fx27-hrjw](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-vc54-fx27-hrjw)): reserved, documentation, transition and site-local ranges are now blocked alongside private ones.
- **Sign-in attempt limits are shared between username and email** ([GHSA-vc54-fx27-hrjw](https://github.com/DrewBrunning/mycorrhizal-crm/security/advisories/GHSA-vc54-fx27-hrjw)): typing either form of the same account now counts toward one lockout budget.

### Internal

- **Custom-field retirement groundwork** ([#3343](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3343)): field definitions can now carry a retired state that bundle export/import preserves, without changing or deleting any existing values.

## [1.8.3] - 2026-12-17

> **Upgrade**: no database migrations. This patch backports security fixes from v1.9.0 to the 1.8 line, plus a Go toolchain and base-image refresh, and ships nothing else. Building from source now requires Go 1.27.5 (was 1.27.4); the published images and APK are unaffected. On first start two one-shot cleanups strip stored copies of read-only relationship, hobby and `X-` field data from your contacts; CardDAV clients refetch the affected cards once.
### Security

- **Saved ntfy and Gotify tokens are no longer sent to a new server** ([#3773](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3773), GHSA-vc54-fx27-hrjw): changing the server address now requires re-entering the token.
- **Saving a contact back no longer copies read-only relationship, hobby and `X-` field data into it** ([#3773](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3773), GHSA-vc54-fx27-hrjw): those copies could outlive their source and ignore its private or secret setting. Copies already stored are removed on upgrade, so DAV clients refetch the affected cards once.
- **Single sign-on respects two-factor sign-in** ([#3773](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3773), GHSA-vc54-fx27-hrjw): an account with an authenticator app or passkey now needs a multi-factor sign-in from the provider or the usual 2FA step, and email linking never attaches to such an account.
- **Server requests to reserved address ranges are blocked, and login lockout counts username and email together** ([#3773](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3773), GHSA-vc54-fx27-hrjw): outbound integrations refuse more non-public addresses, and mixing the two identifiers no longer doubles the attempts allowed.
- **AI assistant (MCP) no longer returns private or secret custom-field values by default** ([#3773](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3773), GHSA-xq98-q9mm-338p): `get_contact` now withholds them unless `include_sensitive` is set, like the other private data.
- **Go toolchain and Docker base-image packages refreshed** ([#3645](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3645)): Go 1.27.5 and x/net v0.64.0 clear the current Go vulnerability reports, and the image's pinned Alpine packages are updated so it builds again.

## [1.8.2] - 2026-12-07

### Added

- **Contact pages have a way back to the list** ([#3290](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3290)): a contact opened from a notification, share or direct link now shows an "All contacts" link above the header.
- **Enrolled biometric devices can be listed and revoked** ([#3301](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3301)): Settings on Android and web now shows every device enrolled for biometric sign-in, with revoke-one and revoke-all; administrators can inspect and revoke a user's devices from the Users page.

### Security

- **Docker images update a base package for CVE-2026-140044** ([#3328](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3328)): the all-in-one and split images now carry the fixed version, clearing the finding that blocked the v1.8.1 publication scan.

## [1.8.1] - 2026-12-06

> **Upgrade**: database migration 000098 runs automatically on first start and keeps every existing row. It replaces the relationship-edge unique index with a partial index scoped to open-ended rows (a relationship with no end date), so an ended relationship no longer blocks a new period for the same pair and type. Rolling back to v1.8.0 is refused while an ended relationship and a current one share the same pair and type, because the older full-tuple unique index cannot be built over both.

### Changed

- **Android: biometric controls show fingerprint and face icons** ([#3304](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3304)): the sign-in, setup, unlock and turn-off actions now use the modality the device reports, including both when both are available.
- **Large address books list faster over CardDAV** ([#3309](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3309)): a first sync or full listing now loads its relationship, tag, preference, entity and custom-field data in a fixed number of lookups instead of several per contact.

### Fixed

- **Dates carry a machine-readable value** ([#3235](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3235)): every date and time the web app shows is wrapped in `<time dateTime>` with an ISO 8601 value, without changing the visible text.
- **Technical abbreviations are explained** ([#3236](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3236)): the first use of CardDAV, CalDAV, API, CSV, VCF, vCard, JSON and OIDC is an `<abbr>` with a translated expansion.
- **Send feedback from the account menu** ([#3237](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3237)): the web account menu and the Android About screen link to the project's new-issue form so a barrier can be reported in the app.
- **Error messages stay until dismissed** ([#3238](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3238)): web error snackbars no longer disappear after eight seconds; they close on the close button or Escape.
- **Multi-step flows expose their steps** ([#3239](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3239)): the contacts-import dialog, source-import wizard and circle/tag triage mark their step lists and current step for assistive technology.
- **Android: a late 401 from the previous session no longer signs you out of the new one** ([#3285](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3285)): requests still in flight when you log out and back in can no longer revoke the fresh session, so the next screen stops bouncing straight back to the sign-in form.
- **Android: theme names and descriptions are shown again in release builds** ([#3299](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3299)): the Settings color-theme picker no longer falls back to raw ids or drops each theme's one-line description after resource shrinking, so it matches web.
- **Android: biometric sign-in prompts on arrival and follows the account** ([#3300](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3300)): an enrolled user is asked for biometrics on the sign-in screen, and signing in with another account removes the previous account's local credential.
- **Emoji initials stay whole** ([#3306](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3306)): a contact, record or network-graph avatar whose name starts with a flag, skin tone or family emoji now shows the whole character instead of a broken letter.
- **A yes or no field you never touched stays empty** ([#3307](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3307)): opening an optional boolean custom field and saving without clicking the switch no longer records No; only a click records an answer.
- **A relationship can be recorded again after it ended** ([#3308](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3308)): a second marriage to the same person, a return to the same employer, or a rekindled friendship is now a new period; only a still-current link of the same type blocks a duplicate.

### Security

- **Malformed API requests no longer expose internal names** ([#3279](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3279)): a JSON body with the wrong shape now gets a plain "request body is invalid" message instead of a Go type and field name.
- **CardDAV checks the account in the request URL** ([#3280](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3280)): a sync request that names another account's address book is now rejected with "not found" instead of a misleading success, covering every CardDAV read and write.

### Internal

- **GitHub Releases also carry the signed Play AAB** ([#1206](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1206)): the release builds `app-play-release.aab` with the same version and upload key as the APK, attaches it, and records its build provenance.

## [1.8.0] - 2026-12-05

> **Upgrade**: database migration 000097 adds a nullable `users.favorite_countries` column; it runs automatically on first start, keeps every existing row, and `NULL` reads as an empty list. Building from source now needs Go 1.27.4 (the published Docker image is unaffected). No API breaks; the two v1.7.0 deprecations keep their 2027-02-25 dates.

### Added

- **Import from older Meerkat versions** ([#2084](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2084)): connecting to a Meerkat from v1.0 to v1.4 now imports normally. You no longer have to click "Try anyway".
- **User guide with screenshots** ([#2244](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2244)): new pages explain contacts, importing, relationships and the network, activities and notes, and occasions and reminders, each with a screenshot of the real app.
- **Documentation for each release** ([#2244](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2244)): the docs site now has a version switcher, so you can read the docs for the release you run, and a "next" version showing what is coming, including the unreleased changelog.
- **Fix dates while reviewing an import** ([#2720](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2720)): when an imported birthday or anniversary can't be read, the review step offers "Fix date" so you can enter the right one. Unfixed rows still import without the date and list a warning. Android needs a v1.8.0+ server.
- **Block a sender after accepting a share** ([#2745](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2745)): on "Shared with me" you can now block someone whose share you already accepted. It ends everything they share with you, and they are not told you blocked them.
- **Color theme setting** ([#3041](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3041)): Settings now has a "Color theme" picker next to light/dark mode. Each theme shows a one-line description of how it looks or who it is for.
- **Cornflower theme** ([#3044](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3044)): a new blue-and-gray colour theme, selectable in Settings, with a cool slate dark mode.
- **Gentian theme** ([#3045](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3045)): a high-contrast, subdued off-white/off-black theme with AAA text, stronger borders and a wider focus ring; it is selected automatically when the system asks for more contrast.
- **Inkcap theme** ([#3056](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3056)): a restrained near-grayscale theme for everyday use, doubling as the monochromacy accommodation — each status colour keeps its own lightness step and stays clear of the brand greys.
- **Lichen theme** ([#3061](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3061)): an opt-in, low-contrast theme for people who find high contrast fatiguing; it is never selected automatically and its picker option explains the trade-off.
- **Violet Cort theme** ([#3062](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3062)): a red-green safe colour theme for protanopia (red-weak/red-blind vision) whose four status colours and brand colour stay distinct after protanopia simulation, in both light and dark mode.
- **Indigo Milkcap theme** ([#3063](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3063)): a red-green safe colour theme for deuteranopia (green-weak/green-blind vision) tuned against deuteranopia simulation rather than reusing the protanopia palette, in both light and dark mode.
- **Wild Orchid theme** ([#3064](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3064)): a blue-yellow safe colour theme for tritanopia that keeps status and brand colours apart after tritanopia simulation, leaning on red/green separation and lightness.
- **Contact pages show item counts on their sections** ([#3165](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3165), [#3201](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3201)): Gifts, Photos, Occasions, Attachments and other list sections read like "Gifts (3)" and update as you add or remove items; empty sections show just their name.
- **Country picker and address display** ([#3204](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3204), [#3205](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3205)): The address Country field is now a searchable list in your language, favourites first, that still accepts any text. Addresses follow each country's line order and "+" phone numbers show in international format.
- **Dashboard summary line** ([#3254](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3254), [#3257](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3257)): the dashboard now shows a one-line summary under the title, such as "25 people · 3 favorites · 1 reminder this week". Parts that are zero are left out.
- **Contact lists show filter counts** ([#3255](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3255), [#3258](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3258)): the All, Favorites and Has contact info filters now show how many contacts each matches.

### Changed

- **Easier-to-navigate documentation site** ([#2244](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2244)): the docs are now grouped into Getting started, Using Mycorrhizal, Self-hosting, Integrations, Releases and Reference, and the full changelog, including upcoming changes, is published on the site.
- **Consistent bordered surfaces** ([#3047](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3047)): cards, panels and the Contacts search and filter block now share one look: a subtle border, one corner radius, and padding between the content and its edge. Floating menus and dialogs keep their shadow.
- **Theme-aware brand mark** ([#3048](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3048)): the sign-in and sidebar mushroom now uses the active theme's primary colour, so Inkcap, Cornflower and the accessibility themes no longer show the fixed Mycorrhizal green.
- **Search sits at the top of the sidebar on wide screens** ([#3048](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3048)): Ctrl+K (⌘K on a Mac) jumps to it from anywhere outside a text field, the top bar keeps only Logout, and the Contacts page's Add, Import and Review duplicates buttons sit beside its title.
- **More expressive contact avatars and consistent surfaces** ([#3048](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3048)): every theme now ships an eight-colour avatar palette for photo-less contacts, and cards, buttons and inset panels share one border and elevation vocabulary.
- **Selected and hovered rows** ([#3100](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3100), [#3099](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3099)): selected menu items, list rows, table rows, nav links and toggle buttons now use a colour from your theme and a bar along the edge, so they no longer rely on colour alone. Text on inset panels and bulk-action bars also meets the contrast floor in every theme.
- **Thicker borders and visible keyboard focus on Android** ([#3107](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3107), [#3108](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3108)): the Gentian (high-contrast) theme now draws thicker borders, and moving through the app with a keyboard or D-pad shows a clear focus ring.
- **Android theming matches the web** ([#3109](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3109), [#3110](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3110), [#3114](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3114), [#3118](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3118)): cards now have an outline and rounder corners, the logo takes your theme's colour, app bars use the theme's brand colour in both light and dark mode, and the selected item in the menu, contact lists and pickers gets a highlight with an edge bar.
- **Android follows the system high-contrast setting** ([#3111](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3111), [#3113](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3113)): until you pick a colour theme, the app switches to the High contrast theme when Android's contrast level is high, and the theme picker now reads clearly with TalkBack.
- **Empty pages that explain themselves** ([#3164](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3164)): an empty Contacts, Activities or Notes page, and the empty Favorites, Birthdays and Reminders cards on the dashboard, now say what they are for and how to add the first item, with an add button where the page already has one.
- **Photo-less avatars match across platforms** ([#3183](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3183)): the Android app now shows two initials on the theme's avatar palette for contacts without a photo, the same colour and letters as the web.
- **Custom-field reordering without dragging** ([#3213](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3213)): each custom field now has visible Move up and Move down buttons next to the drag handle, so you can reorder with taps alone.
- **Accessibility statement** ([#3215](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3215)): the app now claims WCAG 2.2 level AA (was 2.1 AA), with a criterion-by-criterion conformance report to back it.
- **Reminders are grouped as Overdue and Upcoming, with relative dates** ([#3253](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3253), [#3256](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3256)): each reminder now reads "3 days ago" or "in 4 weeks", with the exact date on hover and for screen readers. Complete and skip stay on each row.
- **Source builds now need Go 1.27.4** ([#3262](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3262)): a tooling update raised the minimum Go version for anyone building the server from source. The published Docker image is unaffected.

### Fixed

- **Meerkat import keeps single-line addresses** ([#2084](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2084)): a contact address from an older Meerkat now appears on the imported contact. Before, the import kept it only as a hidden label.
- **Self-hosting guides and links now work on the documentation site** ([#2244](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2244)): the configuration reference, disaster-recovery and migration-recovery runbooks, search-index rebuild, observability guide and source-import mappings were only readable on GitHub; they now appear in the site navigation, including in the docs for 1.7. About 130 links between site pages that showed "page not found" now open the page.
- **Notes filter stays readable on dark themes** ([#3041](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3041)): the selected scope toggle now uses the theme's primary text colour instead of the accent, which fell below WCAG AA on Inkcap, Cornflower and Wild Orchid.
- **Theme colours now meet WCAG contrast for icons, charts and controls** ([#3076](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3076)): secondary and border colours were adjusted, hovered button labels stay readable, and the theme gallery shows only supported secondary uses.
- **Contacts screen exposes a heading to TalkBack** ([#3078](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3078)): heading navigation now lands on the top-bar search field, and the accessibility suite checks ARIA wiring, skip links and dialog structure.
- **Form controls are easier to see in every theme** ([#3096](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3096)): text field outlines, switch tracks and slider rails now use the theme's strong border colour instead of a faint grey, and input placeholders are darker, so they meet WCAG contrast on every theme.
- **Top-bar search stays readable on every theme** ([#3097](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3097)): the search box no longer uses translucent white; its text, placeholder and icons use the theme's top-bar colours, which fixes low contrast on Inkcap, Cornflower and Gentian.
- **Logo visible in Windows High Contrast mode** ([#3098](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3098)): the Mycorrhizal mark on the login page and sidebar no longer disappears when forced colours are on.
- **Android snackbars follow your colour theme** ([#3112](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3112)): the short messages at the bottom of the screen, and their Undo action, now use the selected theme instead of a fixed grey and purple, including the greyscale and High contrast themes.
- **Android keeps your servers when signed out** ([#3148](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3148)): the sign-in screen now lists the servers you have used, so you can pick one with a tap, add another, or forget one after confirming. Clearing the server field no longer erases the saved server.
- **Renaming a household no longer erases its shared address** ([#3163](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3163)): the address is now kept when you rename a household or change its type, and you can view and edit it on the Households page. A contact's page also shows which household they live in, with its address and housemates.
- **Clearer custom-field delete warning** ([#3166](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3166)): deleting a custom field in Settings now says its values on every contact are permanently deleted and cannot be undone, and the data-model docs no longer claim they come back.
- **Editing an address no longer drops its country code** ([#3202](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3202)): an address imported with a country code (for example `GB`) used to lose that code the next time you edited and saved the address in the web app. The code is now kept.
- **Keyboard focus and import Back** ([#3210](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3210), [#3211](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3211), [#3212](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3212)): tabbing backwards no longer leaves the focused control hidden under the top bar, the contacts filter bar stops pinning itself on very short screens (such as 400% zoom), and going Back in the contacts import dialog now keeps your file and choices instead of asking for the file again.
- **Keyboard focus no longer hidden on Android** ([#3218](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3218), [#3219](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3219), [#3223](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3223)): tabbing through the contacts list now scrolls the favourite star clear of the New contact button, the sign-in form scrolls so the focused field stays above the on-screen keyboard, and Tab no longer lands on the closed navigation menu's invisible items.
- **Keyboard focus no longer hides under the contacts filter bar or the side menu** ([#3227](https://github.com/DrewBrunning/mycorrhizal-crm/issues/3227)): tabbing backwards through the contacts list, or through a long side navigation, now keeps the focused control in view instead of leaving it behind the pinned bar.

## [1.7.0] - 2026-11-27

> **Upgrade**: database migrations (000090 to 000096) run automatically on first start. They add
> tables and columns for standing shares, organisations/places/pets, import reports, entity search
> and the per-webhook setting; one rebuilds the audit-log table with every row kept, and one
> re-dates import-merge notes stored as 01.01.0001 to the day the import ran. Rolling back to
> v1.6.x is refused while any organisation, place or pet (including ones in Trash), any link
> between one and a contact, or any custom field made for them exists; delete those first. Two new optional
> settings: `SHARE_DIRECTORY_MODE` (`all` by default; `search` stops users listing each other and
> becomes the default in v2.0.0) and `SHARE_GRANT_RETENTION_DAYS` (30; how long ended standing
> shares are kept), see the [configuration reference](docs/configuration-reference.md).
> Contact webhooks still include private and secret addresses unless you turn that off per
> webhook; that default and the API-token `scope` field are deprecated and change in v2.0.0
> ([deprecation register](docs/deprecations.md)). The Android app hides v1.7.0 features when
> connected to an older server and shows them once it is updated. Building from source now needs
> Go 1.26.10. Breaking for API clients: creating or renaming a circle to a name another circle
> already has now returns 409 `circle_already_exists`, with no deprecation window
> ([ADR 0039](docs/adrs/0039-circle-metadata-and-aggregate-timeline.md#amendment-duplicate-circle-names-are-refused-in-v170-an-accepted-maint-02-break-issue-2441)).

### Added

- **Passwordless passkey sign-in** ([discussion 2355](https://github.com/DrewBrunning/mycorrhizal-crm/discussions/2355)): web and Android now offer "Sign in with a passkey", using your fingerprint, face, screen lock or security-key PIN with no username or password. Android's enrolled biometric sign-in also appears on the login screen as "Sign in with biometrics".
- **Standing shares** ([#2292](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2292), [#2293](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2293), [#2518](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2518), [#2519](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2519)): share a contact, note, activity or circle as a read-only, always-current view the recipient must accept, until you revoke it or it expires. Manage them in Shared with me and Shared by me. Revoking stops future access but cannot take back what was seen.
- **Stop users listing each other when sharing** ([#2787](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2787), [#2658](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2658)): operators can set `SHARE_DIRECTORY_MODE=search` so the share-recipient picker returns only usernames starting with what you type (at least 3 letters, at most 10 results). The default, `all`, is unchanged.
- **Organisations, places and pets** ([#2301](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2301), [#2302](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2302)): a new area lists them with search, and contacts link to them with a primary one. A value from an entity is labelled "from <name>", never edited as the contact's own. Merge duplicates only when you confirm; the graph can show them.
- **Create organisations and places from your contacts** ([#2513](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2513), [#2919](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2919)): a helper groups equal organisation and address values on your contacts. Choose the name, role and primary link, and it links to one you already have instead of creating a second. No contact value is changed.
- **Duplicates and Trash for organisations, places and pets** ([#2499](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2499), [#2520](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2520), [#2446](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2446), [#2498](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2498)): merge possible duplicates in place or mark them Not a duplicate. Deleted ones appear in Trash with a Restore button that brings back their links and custom fields.
- **Choose what a custom field applies to** ([#2499](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2499)): when you add a custom field you can pick contacts, organisations, places or pets. The list shows which kind each field is for; the choice cannot be changed afterwards.
- **Organisations, places and pets in your backups** ([#2300](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2300)): the account bundle and the CSV export now include them with their links, roles, dates and custom fields. A CSV backup's entities restore through their own import endpoint, which never overwrites an existing entity and lists every row it skipped.
- **Search everything from the top bar** ([#2174](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2174), [#2614](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2614), [#2472](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2472)): the search box finds contacts, notes, activities, organisations, places and pets, shows the top three of each, and links to a results page with a tab per category. No match says so, with a clear button.
- **Import review and reports** ([#2210](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2210), [#2464](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2464), [#2465](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2465), [#2741](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2741), [#2524](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2524), [#2186](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2186), [#2187](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2187)): filter the review, fix rows in place, and see every skipped, failed or warned row with its reason, shareable as CSV. A nameless contact takes its email or phone as its name. Meerkat and bundle imports itemize what will not come across. History has View report.
- **Map custom vCard properties to fields** ([#2183](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2183), [#2523](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2523)): when a .vcf file has custom X- properties, a step lets you map each to an existing custom field, create one, or keep it untouched. Mapping to an existing field is greyed out with a reason when you have none.
- **Choose occasion invitees by searching contacts** ([#2177](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2177), [#2178](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2178), [#2526](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2526)): an event's invitee dialog has a contact search, and an Add everyone button for circle suggestions that stops and explains if one cannot be added. A hint appears when you have no circles.
- **Gift preferences** ([#2194](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2194), [#2445](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2445)): media, jewelry and gift ideas each gain an "other" category, and the preference form's "Key" field is now called "Type" (Favorite, Dislike, Allergy, or your own wording). Existing preferences are unchanged.
- **Circle timeline names the member** ([#2361](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2361), [#2522](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2522)): each timeline entry shows which member it is about, and the name opens that contact. An activity shared by several members lists each. The Android app also gains a circle's description, colour and timeline.
- **Email address check** ([#2377](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2377)): contact forms and pages now point out an email that does not look like an address, so you can fix it. Nothing is rejected or changed, so imports and sync still keep every contact.
- **Export account bundle on the web** ([#2678](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2678)): Settings → Data has an Export account bundle button that downloads a complete, re-importable copy of your account, after a reminder that it includes private and secret items.
- **Card list shows who is left out** ([#2676](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2676), [#2786](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2786)): before you download the card list, the Occasions page says how many recipients it holds and how many are skipped for having no postal address or only a private one.
- **Choose what webhooks receive** ([#2888](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2888)): each webhook can leave out private and secret addresses, including their map coordinates. Existing webhooks keep the full data until you change them.
- **Import from Monica on Android** ([#2525](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2525)): Import has a new Monica option. Enter your Monica address and an API token, review each contact, choose add, skip or merge, then share the skipped-row report as a CSV. Not available on this-device-only profiles.
- **Occasions on Android: card list, shopping list and dashboard card** ([#2521](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2521)): contacts get an Occasions section for yearly cards, gifts and invites. Share the card list as a CSV without private or secret addresses, open a 30 or 90 day gift shopping list, and see what is coming on the dashboard.
- **Merge several selected contacts** ([#2197](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2197), [#2212](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2212), [#2365](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2365)): select two or more contacts and choose Merge. Pick the one to keep, then review each other contact's field conflicts in turn. On the web, the list no longer jumps on the first selection.
- **Contacts list pages** ([#2188](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2188)): the web Contacts page has page controls with the total and a page-size choice (25, 50 or 100; 50 by default, up from 10) instead of Load more. The page and size stay in the address; changing page clears the selection.
- **Android hides features an older server does not have** ([#2527](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2527)): connected to a server older than v1.7.0, the app no longer shows standing shares, organisations/places/pets or the import report link, and Trash no longer fails. They reappear once the server is updated.

### Changed

- **Blocking someone also stops one-time shares** ([#2294](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2294)): blocking a person now also ends any one-time contact share you had already sent them, not only standing shares, so they lose access at once.
- **What organisations and places add to your contacts** ([#2298](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2298)): a contact's primary organisation or place shows as an extra organisation or address in vCard, CardDAV and shares, after your own entries, and synced apps pick up changes to it. Pets never do. Nothing is written into the contact.
- **No more duplicate circle names (breaking for API clients)** ([#2362](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2362), [#2444](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2444), [#2441](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2441)): creating or renaming a circle to a name you already use (any letter case) is refused. The API answers 409 `circle_already_exists`; scripts must pick another name. Existing duplicates stay as they are.
- **Tidier web menu** ([#2175](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2175)): Shares, Audit log, Data and, for admins, Users and System pages now sit under Settings in the left menu. Open them with the arrow beside Settings; every page keeps its address.
- **German texts now consistently use the formal Sie** ([#2686](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2686), [#2823](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2823)): the web and Android apps no longer mix du and Sie.

### Deprecated

- **Legacy app-password scope field** ([#2887](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2887)): the old `full`/`carddav` field on the API-token endpoints is deprecated and removed in v2.0.0, not before 2027-02-25; create tokens with explicit access scopes instead. Existing tokens and clients keep working.
- **Webhooks send private and secret addresses by default** ([#2888](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2888), [#2071](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2071)): contact webhooks still include them unless you turn that off per webhook. Leaving them out becomes the default in v2.0.0, not before 2027-02-25, so choose now if you rely on the data.

### Fixed

- **Screen reader names and focus** ([#2673](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2673), [#2706](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2706), [#2906](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2906), [#2907](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2907), [#2911](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2911), [#2918](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2918), [#2920](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2920)): repeated Edit, Delete, Add, Save, Not a duplicate and similar buttons name their item or section, and focus stays put after removing, revoking or a failed Trash restore. Android empty fields read "Add Phone", not "Add".
- **Calmer screen reader announcements and keyboard use** ([#2682](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2682), [#2683](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2683), [#2661](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2661), [#2674](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2674), [#2665](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2665)): notices no longer announce as alerts, the section jump moves focus, Import has a keyboard Choose file button, and Escape asks before discarding an import review or circle edits.
- **Clear messages when the server cannot be reached** ([#2917](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2917), [#2920](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2920), [#2938](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2938), [#2939](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2939), [#2629](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2629), [#2630](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2630), [#2680](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2680)): settings, sign-in and Android contact screens say so in your language, with Retry, instead of raw English errors, and no screen shows a technical error message as it is. A bad Monica address is flagged on its field.
- **Dates, labels and reminders follow your language** ([#2908](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2908), [#2914](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2914), [#2915](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2915), [#2536](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2536), [#2920](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2920), [#2981](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2981)): shared birthdays, occasion dates, reminder titles, date-field masks and, on Android, relation names such as "Coworker" now follow your language and date format. Existing reminders keep their wording.
- **Plainer wording** ([#2681](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2681), [#2950](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2950), [#2626](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2626), [#2909](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2909), [#2910](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2910), [#2912](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2912), [#2211](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2211)): import history says "Skipped in review", "Failed on import" and "Name not kept", private types and life events read as words, and Android Activities explains itself. A custom-property mapping must name its field, an unreachable Meerkat is reported in your language, and import screens keep heading order.
- **Circle and tag triage opens when you have no legacy circles** ([#2936](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2936)): the screen shows its empty state instead of "Unexpected server response", including against an older server.
- **Contact page stays current**: the health score no longer shows the previous contact's while loading, exporting a single contact includes every selected field, not only emails, and changing connection depth or relation filter no longer shows a stale result.
- **Android language and layout** ([#2937](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2937), [#2948](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2948), [#2949](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2949), [#2941](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2941), [#2942](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2942), [#2952](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2952)): System default language now sticks, layouts hold at 200% font size and in landscape, share status chips are easier to tell apart, and the activity Type hint is translated.
- **Android merge and import screens** ([#2935](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2935), [#2944](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2944), [#2945](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2945), [#2951](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2951), [#2943](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2943), [#2604](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2604), [#2605](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2605)): merge conflicts are radio buttons and a finished merge offers Open contact, merging contacts with no addresses works, and import errors stay on screen until you act.
- **Android works with saved data and large accounts** ([#2940](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2940), [#2946](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2946)): saved contacts keep the online A to Z order, and the network overlay shows each contact's role, such as "Employee · Ada Lovelace".
- **Android shares and network load**: shared lists load every page instead of stopping at 100, private or secret addresses survive when you reveal sensitive items, a failed load keeps its reason and Retry beside the overlay, and "moved out" is a known life event.
- **Dates follow your format on Android** ([#2618](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2618), [#2654](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2654), [#2378](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2378), [#2947](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2947)): Trash, import history and circle timelines use your date and time format, without seconds. Date fields, including event Starts and Ends and GeoPulse suggestions, show that format and can be typed.
- **CSV and vCard imports read more files** ([#2662](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2662), [#2669](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2669), [#2688](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2688), [#2595](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2595), [#2913](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2913)): a byte-order mark or Windows-1252 file imports with a warning, a renamed photo or ZIP is refused, the size message states the real limit, and a vCard with only a full name keeps it.
- **Impossible birthdays no longer block an import** ([#2631](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2631), [#2653](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2653)): a birthday or anniversary that is not a real date, such as 1991-02-30, now imports the contact without it and warns on that row, instead of rejecting the row or dropping the date silently.
- **Cancelled imports no longer block new ones** ([#2664](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2664), [#2916](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2916)): cancelling, closing or going back from an import now discards it on the server, which frees its slot. A new CSV or vCard upload also replaces your oldest unconfirmed import instead of refusing for 15 minutes.
- **Import and merge polish** ([#2688](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2688), [#2666](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2666)): the import dialog fills a phone screen, matches with nothing to merge no longer count as updates, merging contacts ends with a message naming the one kept, and the stray "0" in the merge dialog is gone.
- **Standing occasions need a real date** ([#2670](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2670), [#2671](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2671), [#2648](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2648), [#2672](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2672)): saving a standing occasion without a month and day, or with one that does not exist such as 30 February, is refused. The Day list follows the month. Undated occasions stay visible.
- **Duplicate suggestions catch more spellings** ([#2631](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2631)): organisations written as Coop and Co-op, or Acme Ltd and Acme Limited (also Inc, Co and Corp), are now suggested as possible duplicates. Names that only share a word are not.
- **SSO login on the web** ([#2636](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2636)): signing in with your identity provider no longer reloads the login page when the app and API share one address.
- **Sign-in fields and language on load** ([#2675](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2675), [#2718](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2718), [#2685](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2685)): password managers now fill the sign-in and password forms, a signed-out visit no longer triggers a failed request, and a language change reaches your other signed-in browsers.
- **Long names and narrow screens on the web** ([#2677](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2677), [#2704](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2704), [#2684](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2684), [#2874](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2874)): long names, labels and alerts wrap or end in an ellipsis instead of overflowing, and at narrow widths the header keeps Logout readable.
- **Custom fields show on the web contact page** ([#2447](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2447)): custom fields defined for contacts now load and display on a contact page; they were not being fetched, so the page showed none.
- **Notes, activities, Trash and Today** ([#2707](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2707), [#2717](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2717), [#2744](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2744), [#2360](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2360), [#2797](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2797), [#2679](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2679), [#2762](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2762)): Trash dialogs are translated, notes and activities are listed by their own date, newest first, and "today" follows your time zone, so an evening birthday no longer disappears.
- **Small web polish** ([#2363](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2363), [#2901](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2901)): dark mode no longer shows a bright white scrollbar track, and a missing contact keeps its "Contact not found" tab title.
- **Sign-in errors follow your language** ([#2920](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2920)): when the server gives no message, the sign-in, two-factor and passkey error text now appears in German, Spanish, French or Italian instead of English.

### Security

- **Source builds now need Go 1.26.10** ([#2635](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2635)): a dependency update raised the minimum Go toolchain from 1.26.0 to 1.26.10 for anyone building the server from source. The published Docker image is unaffected.
- **Dates on import-merge notes** ([#2663](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2663)): the note added when an import updates an existing contact is now dated when the import ran, instead of 01.01.0001. Existing notes with that date are repaired on upgrade, so timelines sort them correctly.

## [1.6.0] - 2026-11-06

> **Upgrade**: database migrations run automatically on first start. Images are stored in a new
> directory, `IMAGES_DIR` (by default an `images` folder beside your photo folder): add it to your
> backups ([Backups](docs/deployment.md#backups)). `make backup-verify` now also checks the files of
> contacts in Trash, which needs the server's `DATA_ENCRYPTION_KEY` (or `JWT_SECRET_KEY`).
> Narrowing the CardDAV sync scope makes sync clients remove the excluded contacts from the device;
> the server keeps them ([Sync Behavior](docs/carddav.md#sync-behavior)). If you sync contacts over
> CardDAV and deleted any from a sync client on v1.5.1 or earlier, those contacts have no trash
> entry and an incomplete cleanup; there is a repair (see
> [the CardDAV delete repair guide](docs/operations/carddav-delete-repair.md)).

### Added

- **ntfy access token** ([#2339](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2339)): the ntfy settings accept an optional access token, so reminders can be
  sent through a self-hosted ntfy server that requires authentication to publish. Web and Android.
- **Contact trash** ([#2002](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2002)): deleted contacts go to a Trash page on web and Android, where you
  can restore them or delete them permanently. They are purged after `DELETED_RETENTION_DAYS`.
- **Images on activities, notes and contacts** ([#2004](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2004)): attach images to activities and notes,
  keep a photo gallery per contact with a chosen main image, see every image from a contact's notes
  and activities in one place, and mark any image private or secret. Web and Android.
- **CardDAV sync scope** ([#1993](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1993)): choose which circles sync to your phone or other CardDAV
  clients. Everything still syncs by default.
- **Per-contact field visibility** ([#1997](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1997)): hide or show a field on a single contact, and hide
  empty fields. Web and Android.
- **Bulk-edit contact fields** ([#1996](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1996)): set the same fields on a whole selection of contacts.
  Web and Android.
- **Circle descriptions, colours and timelines** ([#1995](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1995)): describe and colour a circle, and see
  its members' notes and activities merged on one timeline.
- **Relationship start and end dates** ([#2001](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2001)): record when a relationship began or ended, such as
  "married 2010-2018".
- **Import into circles and tags** ([#2000](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2000)): give every imported contact the same circles or tags.
  Web and Android.
- **Import from a running Meerkat** ([#2013](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2013)): connect to your Meerkat server instead of uploading
  its database. Photos come across too. Web and Android.
- **Markdown in notes and activities** ([#2005](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2005)): bold, lists, links and other basic formatting
  render safely.
- **Multi-day activities** ([#2006](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2006)): give an activity an end date. Web and Android.
- **Add a contact to existing activities** ([#2007](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2007)) from the contact's page. Web and Android.
- **Type dates directly** ([#2198](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2198)): date fields accept typed dates in your date format, on web and
  Android.
- **Custom sign-in button name** ([#1992](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1992)): set `OIDC_PROVIDER_NAME` to show your provider's name
  instead of a generic label.
- **Translated error messages** ([#2093](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2093)): errors from the server now appear in your language on
  web and Android, and server errors show a reference you can quote when asking for help.

### Changed

- **"This is me" marks the contact as ambient** ([#2193](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2193)), so you are never shown as overdue. The
  option moved to the bottom of the contact menu and asks for confirmation.
- **The Notes page lists all notes** ([#2180](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2180)), with a filter for all or unfiled notes, instead of
  only unfiled ones.
- **The import review badges are filters** ([#2184](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2184)), and per-row actions appear only for duplicates.
- **Clearer explanations** of circles, tags, households, occasions, the prep view and skill labels
  on web and Android.
- **Log from location and Immich linking are hidden** until GeoPulse or Immich is configured.
- **The storage warning needs low free space as well as high use** ([#2182](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2182)), so large disks stop
  showing "degraded" while hundreds of gigabytes remain.

### Deprecated

- **Flat lockout and sign-in error bodies** ([#2107](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2107)): the account-lockout `429` and two OIDC
  errors will use the standard error format in v2.0.0, not before 2027-02-04. Clients that read
  both shapes keep working. See [the deprecation list](docs/deprecations.md).

### Fixed

- **The hobby preference `Sunset` header now names 2027-01-21** ([#1738](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1738)),
  the date in the deprecation list, instead of two days earlier.
- **Busy servers no longer turn away an unlucky save**: concurrent saves wait their turn, so slow
  storage no longer starves one into a "database busy" error, and the audit log keeps up under load.
- **"Export as JSContact" exported every contact** ([#2196](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2196)); it now exports the one you chose.
- **CardDAV deletes, creates and updates now behave like the app**: they use the trash, respect
  the contact limit, and fire webhooks (([#2249](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2249)), ([#2261](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2261)), ([#2255](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2255))).
- **Bulk actions fire contact webhooks** ([#2311](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2311)), so updates and deletes made in bulk reach your
  integrations.
- **Duplicate contact-share imports**, a missed import-link cleanup on delete, and stale note
  lists are fixed (([#2062](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2062)), ([#2063](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2063)), ([#2061](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2061))).
- **Android: sessions and profiles are fully separated** ([#2065](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2065)); offline contact lists respect
  filters (([#2067](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2067))); incoming SMS is handled reliably (([#2066](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2066))).
- **Navigation highlights only the current item** ([#2154](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2154)), and the date picker keeps a steady
  height ([#2199](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2199)).
- **Web: only the reason is shown for invalid input** ([#2094](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2094)), instead of raw field names.
- **Phone-friendly import review** and Android dialog titles wrap correctly.

### Security

- **Purging the trash can no longer remove another account's files** ([#2309](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2309)), and removes the
  image files of purged contacts (([#2310](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2310))).
- **Other accounts' import sessions are indistinguishable from missing ones** ([#2203](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2203)).
- **Image uploads enforce per-owner limits reliably** ([#2313](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2313)).
- **The Monica import no longer follows redirects** ([#2386](https://github.com/DrewBrunning/mycorrhizal-crm/pull/2386)), so your API token is only sent to the
  address you entered. If your Monica URL redirects (for example http to https), enter the final address.
- **Updated dependencies** clear known security advisories.

### Internal

- **Errors carry machine-readable reason codes** with a CI check that blocks new ones without a
  code ([#2098](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2098)).
- **Architecture decisions recorded** for standing shares ([#1998](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1998)) and reusable organisations,
  places and pets ([#1999](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1999)); neither is implemented yet.

## [1.5.1] - 2026-10-27

> **Upgrade**: if you use two-factor authentication with CardDAV or CalDAV, create an app password
> and update your sync client. App passwords and API tokens now have narrower permissions, and an
> API token can no longer create or revoke other tokens. The default Docker Compose file now pulls
> the published image; pin `IMAGE_TAG` if you need reproducible upgrades.

### Added

- **Scoped app passwords and API tokens**
  ([#2010](https://github.com/DrewBrunning/mycorrhizal-crm/issues/2010)): connect contact and
  calendar sync clients and automation with credentials limited to what they need.
- **Third-party license notices** in the container image and Android app
  ([#1880](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1880)).
- **All app languages in Android builds**, so the in-app language picker also works in the Google
  Play build.

### Changed

- **Docker Compose pulls the published image by default**: source builds use the build override
  file, and `IMAGE_TAG` pins a release for reproducible upgrades.
- **Contact and calendar sync imports everything**, instead of stopping at 2,000 contacts or 500
  events.
- **CardDAV and CalDAV clients with unusual ETag headers** are now accepted.

### Fixed

- **CardDAV updates no longer clear circles, how you met, work details, or date periods.**
- **Android: a notification or link that arrives while the app is reopening** is now opened.
- **Android: refreshing a contact no longer undoes a favorite change.**
- **Import errors** no longer repeat "not found".

### Security

- **Contacts no longer show another account's data** when sync identifiers collide.
- **API tokens stop working when their user is deleted**, and the two-factor lockout and
  password-reset races are closed.
- **Account passwords cannot be used for CardDAV or CalDAV when two-factor authentication is on**;
  use an app password instead.
- **App passwords and tokens are scoped to their surface**, so a contact-sync credential cannot be
  used against calendars or to manage credentials.
- **Contact data is scoped to its owner** in every outward projection.
- **Dependency and container updates** clear known security advisories.

## [1.5.0] - 2026-10-24

> **Upgrade**: on first start, dated gifts are set once to their calendar day in your server's
> `REMINDER_TIMEZONE`. A gift entered from another time zone may land a day off; edit it to correct
> it. Database migrations run automatically. Nothing else to do.

### Added

- **Ambient contacts** ([#1733](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1733)): mark
  someone such as a housemate so they never show as overdue. Given gifts now count as interactions.
- **Target closeness per contact**
  ([#1796](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1796)): set how close you want to
  be to someone; the dashboard suggests a reach-out when you fall behind.
- **Grouped custom fields** ([#1730](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1730)):
  give custom fields a group label, shown on web and Android contact pages.
- **Choose how times are shown** ([#1830](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1830)):
  a new time-format setting on web and Android.
- **Share text into a note** ([#1294](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1294)):
  text shared to the web app becomes a note draft.
- **Import contacts from your device's contact picker**
  ([#164](https://github.com/DrewBrunning/mycorrhizal-crm/issues/164)).
- **Format examples on contact fields**
  ([#1725](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1725)): phone, email, and date
  fields show the expected format.
- **Android: date pickers for every date field**
  ([#1726](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1726)), and the app languages
  appear in the system language picker on Android 13 and later.

### Changed

- **Android allows screenshots by default**
  ([#1741](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1741)); an opt-in setting restores
  blocking, and the recent-apps preview is blank on Android 13 and later.
- **Due dates use the calendar day you entered**
  ([#1823](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1823)), fixing off-by-one dates
  west of UTC.
- **The dashboard shows at most 25 rows per block**
  ([#1791](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1791)); Android shows
  "Showing N of M".
- **Skills, work, and anniversaries have their own sections**
  ([#1729](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1729)) on the contact page and
  Android.
- **Android navigation is reorganised** with a grouped drawer, sub-screens, and a navigation rail on
  wide screens.

### Deprecated

- **Hobby preferences** ([#1738](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1738)):
  hobbies now live in the contact's personal info, and existing ones move there on first start. The
  old API category keeps working until v2.0.0, not before 2027-01-21.

### Fixed

- **The contact map renders again**
  ([#1777](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1777)).
- **Failed loads show an error with Retry** instead of an empty page, and an offline reload says so
  ([#1779](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1779)).
- **Phone layouts** no longer overflow, and Add Contact works on phones
  ([#1783](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1783)).
- **Unsaved input is no longer lost**: dialogs and Android forms ask before discarding changes
  ([#1780](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1780)).
- **Screen readers announce page changes** and bulk-selection counts; TalkBack no longer opens the
  Android drawer by accident ([#1917](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1917)).
- **Android: importing contacts no longer crashes** without the contacts permission
  ([#1750](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1750)).
- **Android: the notifications toggle asks for permission** on Android 13 and later.
- **A busy database answers 503** with a retryable error instead of 500.
- **Relationship health explanations** are shown in your language.

### Security

- **Private and secret hobbies stay private**
  ([#1738](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1738)): above-normal entries are
  kept out of sync, shares, and standards exports.
- **Updated web server image** (nginx 1.30.6) to clear known advisories.

## [1.4.3] - 2026-10-15

### Security

- **Updated the bundled web server and compression library** to address security advisories.

## [1.4.2] - 2026-10-14

### Added

- **Conflict detection on web and Android**
  ([#1656](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1656)): if a contact changed
  elsewhere, you are warned before overwriting it.

### Changed

- **Password-reset emails are sent in the background** and rate-limited per account.

### Fixed

- **Android: a notification or deep link that arrives while the app is reopening** is now opened
  ([#1654](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1654)).
- **Android: refreshing a contact no longer undoes a favorite change.**
- **Saving notes, activities, reminders, and life events no longer fails** after the change was
  saved.
- **Import errors no longer leak database details.**

### Security

- **Updated dependencies** to clear known security advisories.

## [1.4.1] - 2026-10-06

### Added

- **Android: GeoPulse location history can suggest activities.**
- **Address sensitivity on web and Android**: mark an individual address as private or secret, with
  a lock indicator.
- **CSV export includes every address** with its coordinates and sensitivity.

### Changed

- **The contact map can look up coordinates before an address is saved**, and shows a basemap when
  you use a custom tile style.
- **Changing an integration or subscription address now requires re-entering its secret**, and
  redirects are not followed with saved credentials.
- **Password-reset requests always answer normally**, even when the reset email cannot be sent.

### Fixed

- **Contact map rendering, clustering, and the accessible contact list.**
- **Editing an activity no longer loses its link to the external service.**
- **CardDAV keeps coordinates and labels with the correct address**, including coordinates that do
  not match a saved address.

### Security

- **Private and secret addresses stay out of MCP search, exports, sync, and shares** unless
  explicitly included.
- **The geocoder cache is per user**, and lookups are bounded.
- **Saved credentials cannot be sent to a redirect target or reused after an address change.**

## [1.4.0] - 2026-10-05

> **Upgrade**: a database migration adds address identifiers automatically. The geocoder is off by
> default; the new map settings, including `MAP_TILE_STYLE_URL` and `GEOCODER_PROVIDER`, are
> optional. The MCP server is now reachable at `/mcp` through the bundled proxy.

### Added

- **Contact map on web and Android**
  ([#1286](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1286)): plot addresses with
  coordinates, choose a basemap, and optionally look up coordinates with a geocoder.
- **GeoPulse location history can suggest activities**
  ([#160](https://github.com/DrewBrunning/mycorrhizal-crm/issues/160)).
- **A read-only MCP server** ([#176](https://github.com/DrewBrunning/mycorrhizal-crm/issues/176))
  lets an AI assistant read your CRM data with your API token.
- **Android: an About screen** showing app and server version.

### Changed

- **Addresses can be marked private or secret**
  ([#1433](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1433)); sensitive addresses stay
  out of sync, exports, shares, and MCP by default.
- **vCard and CardDAV keep coordinates and labels with the right address**
  ([#1434](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1434)).

### Fixed

- **Calendar sync clients receive proper error codes**
  ([#1439](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1439)).
- **Contact map coordinates round-trip correctly** for small values
  ([#1447](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1447)).

### Security

- **The geocoder is off by default**; when enabled, only the chosen address is sent, through
  guarded requests.
- **Location data is never written to logs.**

## [1.3.0] - 2026-10-01

### Added

- **Android local mode** ([#1108](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1108)):
  use the app entirely on your phone.
- **Server profiles** ([#1261](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1261)):
  switch between multiple Mycorrhizal servers.
- **Account bundles** ([#1259](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1259)):
  export a full account and import it elsewhere, with local backup and restore on Android.
- **Private Atom feeds for contacts**
  ([#1274](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1274)), with a management screen.
- **Passkeys for web and Android login**
  ([#593](https://github.com/DrewBrunning/mycorrhizal-crm/issues/593),
  [#1293](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1293)), including recovery codes.
- **Admins can reset a locked-out user's two-factor authentication**
  ([#596](https://github.com/DrewBrunning/mycorrhizal-crm/issues/596)).
- **Deep links and share-to-CRM on Android**
  ([#1269](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1269),
  [#1271](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1271)): open a contact from a link
  or share text into a note draft.
- **Web push notifications open the linked contact**
  ([#1270](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1270)).
- **Android: a migration wizard** moves a local account onto a server.

### Changed

- **Android navigation is reorganised**, with a paged timeline explorer and save buttons kept above
  the fold.

### Fixed

- **Merging contacts no longer loses occasions, event attendance, or feeds**
  ([#1309](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1309)).
- **Account bundles preserve photos, relationship details, and mailing flags.**
- **Deleting a user or contact removes all related data**
  ([#1310](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1310)).
- **Second-factor and passkey flows are safer**, including adding a second factor and removing the
  last passkey.

### Security

- **Two-factor and passkey fixes close account-takeover paths.**
- **Local-mode sessions are isolated** and no longer time out or clear unexpectedly.

## [1.2.0] - 2026-09-26

### Added

- **Relationship health**: the network graph colors contacts by how well you are staying in touch.
- **Occasions** ([#1222](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1222)): recurring
  card, gift, and invite obligations.
- **Events with invitee lists and RSVP tracking** on web and Android
  ([#1228](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1228)).
- **Temporal periods** ([#354](https://github.com/DrewBrunning/mycorrhizal-crm/issues/354)): record
  when an employer, title, or address applied, with suggestions for life events.
- **Deceased contacts** ([#1193](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1193)),
  driven by a death anniversary; they drop out of birthday, cadence, and reach-out prompts.
- **Hobby proficiency levels** ([#246](https://github.com/DrewBrunning/mycorrhizal-crm/issues/246)).
- **Data decay reminders** ([#352](https://github.com/DrewBrunning/mycorrhizal-crm/issues/352)) to
  confirm contact details are still current.
- **Custom fields can be reordered** on web and Android.

### Changed

- **The network graph remembers your circle filter**
  ([#350](https://github.com/DrewBrunning/mycorrhizal-crm/issues/350)).

### Fixed

- **New occasions no longer start active unexpectedly.**

### Security

- **Occasion exports are protected against spreadsheet formula injection.**

## [1.1.0] - 2026-09-23

> **Upgrade**: servers older than v1.0.0 are no longer supported and the Android app refuses them.
> Android now has separate F-Droid, Obtainium, and Google Play builds; the GitHub release APK is
> named `app-obtainium-release.apk`. Moving between Android channels requires uninstall and
> reinstall because each store signs with a different key.

### Added

- **Android: custom field management** and per-contact value editing.
- **Android: "Mark as Me"** with a You badge.
- **Android: choose which contact fields are shown and editable.**
- **Android: selective export, CSV import with history, and Immich sync**
  ([#835](https://github.com/DrewBrunning/mycorrhizal-crm/issues/835),
  [#834](https://github.com/DrewBrunning/mycorrhizal-crm/issues/834),
  [#836](https://github.com/DrewBrunning/mycorrhizal-crm/issues/836)).
- **Android: connection screens** for Paperless, Seafile, and Nextcloud.
- **Android: missed call and SMS activity is now captured**
  ([#1127](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1127)).

### Changed

- **Android distribution channels**
  ([#1133](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1133)): F-Droid, Obtainium, and
  Google Play builds, with the Play build omitting call and SMS logging.
- **Servers below v1.0.0 are no longer supported**
  ([#1170](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1170)).

### Security

- **Android backups are disabled** on the F-Droid and Play builds.

## [1.0.0] - 2026-09-21

The first stable release.

### Added

- **Contacts** with a standards-based card model, custom fields, circles, and tags.
- **Relationships, households, and pets**, with a network graph.
- **Staying in touch**: cadence, favorites, Prep View, a conversation agenda, and reminders by
  email, ntfy, Gotify, or browser push.
- **Life events, deceased contacts, and gift tracking**, plus links to Immich, Paperless, Seafile,
  and Nextcloud.
- **CardDAV and CalDAV sync**, vCard 3.0/4.0 and JSContact export, full backup and restore, and
  one-time contact sharing.
- **Two-factor authentication, OIDC single sign-on, and API tokens.**
- **A native Android app** with offline cache and favorites.

## [0.9.0] - 2026-09-19

### Internal

- **Release validation is composed from reusable checks** ([#1161](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1161)), and the Release is now owned by the publish workflow ([#1162](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1162)). A durable record lets a failed release be resumed ([#1164](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1164)).

### Fixed

- **Android: the dashboard benchmark logs in and loads reliably.**
- **Background jobs retry a briefly busy database** instead of failing on lock acquire or release.

## [0.8.8] - 2026-09-18

### Internal

- **Releases carry a residual-risk record and a per-release security delta** ([#953](https://github.com/DrewBrunning/mycorrhizal-crm/issues/953)).

## [0.8.7] - 2026-09-18

### Added

- **Optional per-account resource quotas** ([#950](https://github.com/DrewBrunning/mycorrhizal-crm/issues/950)): four `PER_USER_*` variables cap what one account can create on a shared instance. They default to unlimited.
- **Android: delete activities from the inbox**, and pull to refresh on lists.

### Fixed

- **Android: a missing contact id shows its error** instead of an empty state.
- **Release workflow can resume** when a final release fails before the tag.

### Security

- **The scheduled integrity check verifies the audit hash chain** ([#1146](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1146)) and raises an alert if it is broken.

## [0.8.6] - 2026-09-17

Maintenance release with no user-visible changes.

## [0.8.5] - 2026-09-17

> **Upgrade**: 15 configuration variables are now range-checked at start. A value outside its
> documented range stops the server from starting ([#1107](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1107)). Check your settings before upgrading.

### Changed

- **Configuration is validated at start** ([#933](https://github.com/DrewBrunning/mycorrhizal-crm/issues/933)): invalid or out-of-range settings fail fast with a message naming the variable. A configuration register lists every setting.

### Removed

- **The unused `RESEND_TO_EMAIL` variable.**

## [0.8.4] - 2026-09-17

> **Upgrade**: if only some of `OIDC_PROVIDER_URL`, `OIDC_CLIENT_ID` and `OIDC_CLIENT_SECRET` are
> set, or the provider URL is malformed, the server now refuses to start ([#1106](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1106)). On an internet-facing
> instance with any `*_BLOCK_PRIVATE_URLS` flag off, start now logs a warning.

### Changed

- **Incomplete single sign-on settings fail at start** instead of failing at login.

### Security

- **Request-smuggling and filename-injection behaviour is pinned**, and the bundled web server is hardened.
- **Gradle dependencies are locked** and expired dependency exceptions escalate.

## [0.8.3] - 2026-09-16

### Fixed

- **Dates**: day-only imports and date-and-time values normalise correctly.
- **Email and phone labels, and other online services, are no longer silently dropped** in format conversion.
- **Exports**: very long loss reports are truncated efficiently.
- **Android**: fixes for session handling, secure erase and concurrency found through coverage analysis.

## [0.8.2] - 2026-09-15

> **Upgrade**: after the server upgrade, an Android app older than this release can no longer sign
> in with single sign-on ([#1043](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1043)). Update the app.

### Fixed

- **Android single sign-on no longer hands the session token to the app directly** ([#965](https://github.com/DrewBrunning/mycorrhizal-crm/issues/965)): the return is bound to PKCE and carries a one-time code.
- **Android**: logout ends the session and push registration, server deletions reach the offline copy, and the offline database passphrase is saved before encryption.
- **Web**: dates show in local time, not UTC; search results cannot be overwritten by a slower, older request; a failed side request no longer shows a contact as not found.

## [0.8.1] - 2026-09-14

> **Upgrade**: several start-up checks are stricter.
> - `DELETED_RETENTION_DAYS=0` now keeps deleted rows forever, as documented; it used to purge them. A negative value stops start-up ([#1008](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1008)).
> - A corrupt database, or one with tables but no migration record, refuses to start or migrate. Restore a backup ([#1019](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1019)).
> - `make backup` and `make backup-verify` need the same encryption key as the server and write a `.manifest.json` beside each snapshot. Copy it with the snapshot ([#1027](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1027)).
> - `TRUSTED_PROXIES` defaults to loopback; `0.0.0.0/0` and `::/0` are refused ([#1034](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1034)).
> - New login-spray protection is on by default; see `AUTH_SPRAY_ENABLED` ([#1036](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1036)).
> - Android logs only calls and messages that match a contact by default ([#1037](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1037)).

### Added

- **Login-spray detection** ([#1036](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1036)): a burst of failed logins from many sources raises an alert and briefly throttles unfamiliar sources.

### Changed

- **Rate limits group IPv6 clients by /64 network.**

### Fixed

- **Concurrent edits can no longer overwrite each other** (the revision compare-and-swap).
- **Duplicate relationships are removed and prevented** ([#928](https://github.com/DrewBrunning/mycorrhizal-crm/issues/928)); a migration cleans existing duplicates.
- **Purge jobs report failures**, and purging also clears integration settings, subscriptions and suggestions of deleted contacts ([#978](https://github.com/DrewBrunning/mycorrhizal-crm/issues/978)).
- **Backups are signed** ([#1027](https://github.com/DrewBrunning/mycorrhizal-crm/issues/1027)): `backup_stale` now measures your `make backup` schedule.

## [0.7.0] - 2026-09-13

### Added

- **Release candidates**, mandatory release gates, reproducible release artifacts and SLSA provenance for releases ([#446](https://github.com/DrewBrunning/mycorrhizal-crm/issues/446), [#447](https://github.com/DrewBrunning/mycorrhizal-crm/issues/447), [#448](https://github.com/DrewBrunning/mycorrhizal-crm/issues/448), [#499](https://github.com/DrewBrunning/mycorrhizal-crm/issues/499)).
- **Android: calendar and contact sync management** with a sync-health view.

### Fixed

- **Web accessibility findings** from the automated sweep ([#196](https://github.com/DrewBrunning/mycorrhizal-crm/issues/196)).
- **Android: the "server outdated" notice** floats above the bottom bar.

### Internal

- **Versioning, changelog and governance policies** were written ([#445](https://github.com/DrewBrunning/mycorrhizal-crm/issues/445), [#449](https://github.com/DrewBrunning/mycorrhizal-crm/issues/449), [#508](https://github.com/DrewBrunning/mycorrhizal-crm/issues/508)).

## [0.6.12] - 2026-09-10

### Added

- **Sessions are recorded on the server** ([#866](https://github.com/DrewBrunning/mycorrhizal-crm/issues/866)): sign out a single device, and sessions expire when idle.

### Fixed

- **Three web-server defects**: a port leaked from the `.well-known` path, export returned 502, and the import limits were unreachable ([#865](https://github.com/DrewBrunning/mycorrhizal-crm/issues/865), [#863](https://github.com/DrewBrunning/mycorrhizal-crm/issues/863), [#876](https://github.com/DrewBrunning/mycorrhizal-crm/issues/876)).
- **CardDAV returns 404 or 401**, not 500, for unknown collections ([#874](https://github.com/DrewBrunning/mycorrhizal-crm/issues/874)).

### Security

- **Login timing no longer reveals which accounts exist** ([#862](https://github.com/DrewBrunning/mycorrhizal-crm/issues/862)); lockout no longer locks out other users ([#867](https://github.com/DrewBrunning/mycorrhizal-crm/issues/867)).
- **Accepted two-factor codes are single-use** ([#873](https://github.com/DrewBrunning/mycorrhizal-crm/issues/873)).
- **An admin cannot demote or delete another admin** ([#871](https://github.com/DrewBrunning/mycorrhizal-crm/issues/871)).
- **Health checks without a sign-in show less detail** ([#864](https://github.com/DrewBrunning/mycorrhizal-crm/issues/864)); API responses are not cached ([#872](https://github.com/DrewBrunning/mycorrhizal-crm/issues/872)); the webhook error oracle is closed ([#869](https://github.com/DrewBrunning/mycorrhizal-crm/issues/869)).

## [0.6.11] - 2026-09-08

### Added

- **Operator documentation set** ([#486](https://github.com/DrewBrunning/mycorrhizal-crm/issues/486)).
- **Unicode normalisation in search** ([#485](https://github.com/DrewBrunning/mycorrhizal-crm/issues/485)): names compare equal however they are encoded.

### Fixed

- **Dates**: one rule for 29 February, correct days-until across daylight-saving changes ([#482](https://github.com/DrewBrunning/mycorrhizal-crm/issues/482), [#483](https://github.com/DrewBrunning/mycorrhizal-crm/issues/483)).

## [0.6.10] - 2026-09-07

### Added

- **Android: two-factor sign-in** ([#814](https://github.com/DrewBrunning/mycorrhizal-crm/issues/814)), **app lock with biometrics** ([#722](https://github.com/DrewBrunning/mycorrhizal-crm/issues/722)), duplicate review, contact attachments and dataset export ([#710](https://github.com/DrewBrunning/mycorrhizal-crm/issues/710)).
- **Android: call and SMS tracking asks for permission** ([#721](https://github.com/DrewBrunning/mycorrhizal-crm/issues/721)).
- **Android: forced update** when the server requires a newer app ([#528](https://github.com/DrewBrunning/mycorrhizal-crm/issues/528)).
- **Web: session expiry recovery** and a warning before leaving a form with unsaved changes ([#557](https://github.com/DrewBrunning/mycorrhizal-crm/issues/557)).

### Fixed

- **Android: the server address stays filled in after logout** ([#723](https://github.com/DrewBrunning/mycorrhizal-crm/issues/723)).

## [0.6.9] - 2026-09-04

> **Upgrade**: upgrading into v0.6.1 to v0.6.8 from v0.6.0 or older, on an instance with audit history,
> crash-loops at start. Upgrade to v0.6.9 or later directly ("Historical defect" in
> [upgrade compatibility](docs/upgrade-compatibility.md)).

### Changed

- **Faster relationship graph traversal** ([#792](https://github.com/DrewBrunning/mycorrhizal-crm/issues/792)).
- **Go 1.27.1** toolchain.

### Fixed

- **Upgrade crash-loop** while backfilling encrypted fields on databases with audit history.

## [0.6.8] - 2026-09-02

### Added

- **Database health check and `doctor` command** ([#460](https://github.com/DrewBrunning/mycorrhizal-crm/issues/460)).
- **Search index rebuild and consistency checks** ([#461](https://github.com/DrewBrunning/mycorrhizal-crm/issues/461), [#462](https://github.com/DrewBrunning/mycorrhizal-crm/issues/462)).

### Fixed

- **Remote photo links survive a plain save.**

## [0.6.7] - 2026-09-02

### Added

- **Safe concurrent edits** ([#456](https://github.com/DrewBrunning/mycorrhizal-crm/issues/456)): updates use `If-Match`, and `Idempotency-Key` makes retries safe ([#459](https://github.com/DrewBrunning/mycorrhizal-crm/issues/459)).
- **Missed scheduled jobs run once** after downtime ([#526](https://github.com/DrewBrunning/mycorrhizal-crm/issues/526)).

## [0.6.6] - 2026-09-01

> **Upgrade**: migrations now take a verified backup first and refuse to run without one ([#530](https://github.com/DrewBrunning/mycorrhizal-crm/issues/530)).
> Make sure the backup directory (or `MYCORRHIZAL_PRE_MIGRATION_BACKUP_DIR`) is writable before upgrading.

### Added

- **Backup before every migration** ([#530](https://github.com/DrewBrunning/mycorrhizal-crm/issues/530)), restore tests across versions, and documented recovery goals and disaster-recovery boundaries ([#506](https://github.com/DrewBrunning/mycorrhizal-crm/issues/506), [#455](https://github.com/DrewBrunning/mycorrhizal-crm/issues/455)).

## [0.6.5] - 2026-09-01

### Added

- **Import assistants for Monica and Meerkat** on the web ([#549](https://github.com/DrewBrunning/mycorrhizal-crm/issues/549), [#550](https://github.com/DrewBrunning/mycorrhizal-crm/issues/550)).
- **vCard and JSContact `X-` properties** import as custom fields ([#514](https://github.com/DrewBrunning/mycorrhizal-crm/issues/514)).
- **Export loss report** ([#442](https://github.com/DrewBrunning/mycorrhizal-crm/issues/442)): an export says what the target format cannot hold.

## [0.6.4] - 2026-08-30

> **Upgrade**: the supported upgrade floor is v0.6.0. Migrations refuse a dirty, newer or older-than-floor
> database instead of guessing ([#439](https://github.com/DrewBrunning/mycorrhizal-crm/issues/439), [#546](https://github.com/DrewBrunning/mycorrhizal-crm/issues/546)).

### Added

- **Monica and Meerkat import mappings** ([#351](https://github.com/DrewBrunning/mycorrhizal-crm/issues/351), [#353](https://github.com/DrewBrunning/mycorrhizal-crm/issues/353)).

### Fixed

- **Contacts created through the API now have a card UID** ([#693](https://github.com/DrewBrunning/mycorrhizal-crm/issues/693)).

## [0.6.3] - 2026-08-29

### Added

- **Revision tokens for contacts** ([#591](https://github.com/DrewBrunning/mycorrhizal-crm/issues/591)), groundwork for safe concurrent edits.

### Internal

- **Testing**: visual regression, failure injection, property-based and round-trip tests.

## [0.6.2] - 2026-08-28

### Added

- **Observability**: separate liveness, readiness and deep health checks ([#421](https://github.com/DrewBrunning/mycorrhizal-crm/issues/421)), request correlation IDs ([#425](https://github.com/DrewBrunning/mycorrhizal-crm/issues/425)), opt-in `/metrics` ([#389](https://github.com/DrewBrunning/mycorrhizal-crm/issues/389)), an admin system-status page ([#649](https://github.com/DrewBrunning/mycorrhizal-crm/issues/649)) and alerts when a subsystem fails or recovers ([#428](https://github.com/DrewBrunning/mycorrhizal-crm/issues/428)).
- **Update check** ([#650](https://github.com/DrewBrunning/mycorrhizal-crm/issues/650)): opt-in notice of a newer version.
- **Storage growth projection** with thresholds ([#652](https://github.com/DrewBrunning/mycorrhizal-crm/issues/652)).
- **Import history** ([#651](https://github.com/DrewBrunning/mycorrhizal-crm/issues/651)).

### Security

- **Webhook records are trimmed** ([#622](https://github.com/DrewBrunning/mycorrhizal-crm/issues/622)); GORM query logs no longer include personal values ([#621](https://github.com/DrewBrunning/mycorrhizal-crm/issues/621)).
- **Single sign-on cookies follow `COOKIE_SECURE`.**

## [0.6.1] - 2026-08-27

### Added

- **Android: admin user management** ([#348](https://github.com/DrewBrunning/mycorrhizal-crm/issues/348)).
- **CardDAV sync conflicts are shown** when a local edit was overwritten.
- **`security.txt`** at `/.well-known/security.txt` ([#363](https://github.com/DrewBrunning/mycorrhizal-crm/issues/363)).

### Security

- **Weak or default `JWT_SECRET_KEY` stops start-up** ([#393](https://github.com/DrewBrunning/mycorrhizal-crm/issues/393)).
- **Sensitive fields are encrypted at rest** ([#380](https://github.com/DrewBrunning/mycorrhizal-crm/issues/380)), including the Android offline copy ([#385](https://github.com/DrewBrunning/mycorrhizal-crm/issues/385)).
- **Tamper-evident audit log** with a hash chain ([#381](https://github.com/DrewBrunning/mycorrhizal-crm/issues/381)).
- **Session cookies use `SameSite=Strict`**; added `Permissions-Policy` and HSTS headers ([#364](https://github.com/DrewBrunning/mycorrhizal-crm/issues/364)).
- **Log fields are sanitised** and sensitive query values redacted ([#394](https://github.com/DrewBrunning/mycorrhizal-crm/issues/394), [#365](https://github.com/DrewBrunning/mycorrhizal-crm/issues/365)); errors no longer leak panics or database details ([#366](https://github.com/DrewBrunning/mycorrhizal-crm/issues/366)).

## [0.6.0] - 2026-08-22

> **Upgrade**: this release is the first supported-upgrade floor. Upgrading to it from an older
> release takes two steps ([upgrade compatibility](docs/upgrade-compatibility.md#what-happens-below-the-floor)).

### Added

- **Event-driven reach-out suggestions** ([#177](https://github.com/DrewBrunning/mycorrhizal-crm/issues/177)).

### Fixed

- **Android**: gifts section, registration gate and launcher icon fixes.
- **Web accessibility**: Add Contact dialog errors, audit-log target size and text spacing.

### Internal

- **Test and supply-chain tooling**: coverage reporting, SBOM and signed provenance, Dependabot.
