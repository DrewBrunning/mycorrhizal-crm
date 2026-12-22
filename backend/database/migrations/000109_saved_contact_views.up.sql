-- Saved contact-list views (issue #3835): a named, per-user combination of
-- the contact list's filters + sort. Per-user UI configuration, hard-deleted
-- with the account (like circles/tags), with a per-user case-insensitive
-- unique name so the same user's views stay distinguishable.
CREATE TABLE saved_contact_views (
    id TEXT PRIMARY KEY,
    created_at DATETIME,
    updated_at DATETIME,
    user_id INTEGER NOT NULL,
    name TEXT NOT NULL,
    search TEXT NOT NULL DEFAULT '',
    circle TEXT NOT NULL DEFAULT '',
    favorites BOOLEAN NOT NULL DEFAULT 0,
    has_contact_info BOOLEAN NOT NULL DEFAULT 0,
    include_archived BOOLEAN NOT NULL DEFAULT 0,
    sort TEXT NOT NULL DEFAULT 'name' CHECK (sort IN ('name', 'updated_at')),
    sort_order TEXT NOT NULL DEFAULT 'asc' CHECK (sort_order IN ('asc', 'desc')),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX idx_saved_contact_views_user_id ON saved_contact_views(user_id);
CREATE UNIQUE INDEX idx_saved_contact_views_user_name
    ON saved_contact_views(user_id, name COLLATE NOCASE);
