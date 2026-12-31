-- Backups of persistent instances. No foreign keys: a backup outlives its instance, its group and its root.
CREATE TABLE backups (
    id            text PRIMARY KEY,
    state         text        NOT NULL,
    reason        text        NOT NULL,
    note          text,
    instance_id   text        NOT NULL,
    instance_name text        NOT NULL,
    kind          text        NOT NULL,
    group_name    text        NOT NULL,
    version       text,
    root_id       text        NOT NULL,
    root_name     text        NOT NULL,
    size_bytes    bigint      NOT NULL DEFAULT 0,
    data_bytes    bigint      NOT NULL DEFAULT 0,
    files         integer     NOT NULL DEFAULT 0,
    warnings      jsonb       NOT NULL DEFAULT '[]',
    error         text,
    created_at    timestamptz NOT NULL,
    finished_at   timestamptz,
    restoring_to  text,
    restored_at   timestamptz,
    -- Last change of the state by the controller, to tell it from what a node knew before.
    changed_at    timestamptz NOT NULL
);
CREATE INDEX backups_instance ON backups (instance_id, created_at DESC);
