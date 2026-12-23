-- Saved contact-list views (issue #3835): a named, per-user combination of
-- the contact list's filters + sort. Soft-deleted like link_field_types, so the
-- unique name index is partial: a deleted name can be reused. circle_id has no
-- foreign key on purpose — circles are hard-deleted and the view outlives them.
CREATE TABLE saved_contact_views (
    id TEXT PRIMARY KEY,
    created_at DATETIME,
    updated_at DATETIME,
    deleted_at DATETIME,
    user_id INTEGER NOT NULL,
    name TEXT NOT NULL,
    search TEXT NOT NULL DEFAULT '',
    circle_id TEXT,
    favorites BOOLEAN NOT NULL DEFAULT 0,
    has_contact_info BOOLEAN NOT NULL DEFAULT 0,
    include_archived BOOLEAN NOT NULL DEFAULT 0,
    sort TEXT NOT NULL DEFAULT 'name' CHECK (sort IN ('name', 'updated_at')),
    sort_order TEXT NOT NULL DEFAULT 'asc' CHECK (sort_order IN ('asc', 'desc')),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);
CREATE INDEX idx_saved_contact_views_user_id ON saved_contact_views(user_id);
CREATE INDEX idx_saved_contact_views_deleted_at ON saved_contact_views(deleted_at);
-- lower() folds ASCII only. The controller's strings.EqualFold check folds all of
-- Unicode and runs inside an immediate (write-locked) transaction, so it is the
-- rule users see; this index is the backstop and never rejects more than it does.
CREATE UNIQUE INDEX idx_saved_contact_views_user_name
    ON saved_contact_views(user_id, lower(name)) WHERE deleted_at IS NULL;
