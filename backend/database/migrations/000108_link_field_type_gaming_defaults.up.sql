-- Issue #3881: add the gaming-platform link field type defaults (Steam, Xbox,
-- PlayStation, Nintendo Switch) to every user who already has link field
-- types. Users with no rows at all are seeded with the full new slice lazily
-- by the first list call (seedLinkFieldTypesIfEmpty), so they need nothing here.
--
-- Appended to LinkFieldTypeDefaults at positions 19-22 so new users get the
-- same set the migration adds to existing users. A user's existing row with
-- the same name in any case — live (they created it) or soft-deleted (they
-- deliberately removed it) — wins and this migration skips that name.
INSERT INTO link_field_types (
    id, created_at, updated_at, deleted_at, user_id, name, protocol,
    category, icon, is_default, position
)
SELECT
    lower(
        hex(randomblob(4)) || '-' ||
        hex(randomblob(2)) || '-4' ||
        substr(hex(randomblob(2)), 2) || '-' ||
        substr('89ab', 1 + (abs(random()) % 4), 1) ||
        substr(hex(randomblob(2)), 2) || '-' ||
        hex(randomblob(6))
    ),
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP,
    NULL,
    u.user_id,
    d.name,
    d.protocol,
    'social',
    d.icon,
    1,
    u.max_position + ROW_NUMBER() OVER (PARTITION BY u.user_id ORDER BY d.ord)
FROM (
    SELECT user_id, MAX(position) AS max_position
    FROM link_field_types
    GROUP BY user_id
) AS u
CROSS JOIN (
    SELECT 1 AS ord, 'Steam' AS name, 'https://steamcommunity.com/id/{value}' AS protocol, 'mdiSteam' AS icon
    UNION ALL SELECT 2, 'Xbox', 'https://account.xbox.com/en-us/profile?gamertag={value}', 'mdiMicrosoftXbox'
    UNION ALL SELECT 3, 'PlayStation', '', 'mdiSonyPlaystation'
    UNION ALL SELECT 4, 'Nintendo Switch', '', 'mdiNintendoSwitch'
) AS d
WHERE NOT EXISTS (
    SELECT 1
    FROM link_field_types AS existing
    WHERE existing.user_id = u.user_id
      AND lower(existing.name) = lower(d.name)
);
