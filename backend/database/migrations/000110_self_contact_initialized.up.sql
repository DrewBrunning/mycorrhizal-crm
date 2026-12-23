-- Self-contact creation happens at most once per account (issue #3987).
--
-- users.self_contact_initialized records "this account has had a self contact,
-- or has chosen to have none". EnsureSelfContact does nothing once it is true,
-- so clearing the "Me" pointer or deleting that contact is final until the user
-- marks a contact again. It sits beside users.self_contact_vcard_uid (the
-- pointer it qualifies), so it is CRM-only bookkeeping and never reaches the
-- neutral Card, vCard/JSContact, CardDAV or any API response.
--
-- Backfill: an existing non-null pointer means the account has had a self
-- contact (even if the contact is in the trash or the account is soft-deleted).
-- Accounts with a NULL pointer keep false: an empty pointer cannot tell "never
-- had one" from "cleared", so they get at most one more automatic contact.
-- No contact is created, changed or removed by this migration.
ALTER TABLE users ADD COLUMN self_contact_initialized BOOLEAN NOT NULL DEFAULT 0;
UPDATE users SET self_contact_initialized = 1 WHERE self_contact_vcard_uid IS NOT NULL;
