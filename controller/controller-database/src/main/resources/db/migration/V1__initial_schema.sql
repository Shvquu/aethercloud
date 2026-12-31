-- AETHER controller schema. All timestamps are UTC (timestamptz).

CREATE TABLE controller_leader (
    singleton     boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    controller_id text        NOT NULL,
    epoch         bigint      NOT NULL,
    acquired_at   timestamptz NOT NULL
);

CREATE TABLE roots (
    id              text PRIMARY KEY,
    name            text             NOT NULL,
    description     text,
    hostname        text,
    public_address  text,
    private_address text,
    network         text,
    region          text,
    latitude        double precision,
    longitude       double precision,
    tags            jsonb            NOT NULL DEFAULT '[]',
    priority        integer          NOT NULL DEFAULT 0,
    state           text             NOT NULL,
    limits          jsonb            NOT NULL,
    hardware        jsonb,
    created_at      timestamptz      NOT NULL
);
CREATE UNIQUE INDEX roots_name ON roots (lower(name));

CREATE TABLE root_groups (
    name        text PRIMARY KEY,
    description text
);

CREATE TABLE root_group_members (
    root_id    text NOT NULL REFERENCES roots ON DELETE CASCADE,
    group_name text NOT NULL REFERENCES root_groups ON DELETE CASCADE,
    PRIMARY KEY (root_id, group_name)
);

-- The agent running on a root. Its private key never leaves the machine.
CREATE TABLE nodes (
    id               text PRIMARY KEY,
    root_id          text        NOT NULL UNIQUE REFERENCES roots ON DELETE CASCADE,
    public_key       text,
    agent_version    text,
    protocol_version integer     NOT NULL DEFAULT 0,
    enrolled_at      timestamptz,
    last_heartbeat   timestamptz
);

CREATE TABLE enrollment_tokens (
    token_hash text PRIMARY KEY,
    node_id    text        NOT NULL REFERENCES nodes ON DELETE CASCADE,
    expires_at timestamptz NOT NULL
);

CREATE TABLE groups (
    name       text PRIMARY KEY,
    kind       text        NOT NULL,
    spec       jsonb       NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);
CREATE UNIQUE INDEX groups_name ON groups (lower(name));

-- Scaling decisions survive controller restarts.
CREATE TABLE group_scaling (
    group_name     text PRIMARY KEY REFERENCES groups ON DELETE CASCADE,
    target         integer     NOT NULL,
    last_action_at timestamptz
);

CREATE TABLE instances (
    id              text PRIMARY KEY,
    name            text             NOT NULL,
    kind            text             NOT NULL,
    group_name      text             NOT NULL REFERENCES groups,
    software        text             NOT NULL,
    version         text             NOT NULL,
    root_id         text REFERENCES roots,
    pinned_root     boolean          NOT NULL DEFAULT false,
    state           text             NOT NULL,
    desired         text             NOT NULL,
    persistent      boolean          NOT NULL,
    maintenance     boolean          NOT NULL DEFAULT false,
    port            integer          NOT NULL DEFAULT 0,
    memory_mb       integer          NOT NULL,
    ram_limit_mb    integer          NOT NULL,
    cpu_limit       double precision NOT NULL,
    disk_mb         integer          NOT NULL,
    crashes         integer          NOT NULL DEFAULT 0,
    last_error      text,
    not_before      timestamptz,
    created_at      timestamptz      NOT NULL,
    started_at      timestamptz,
    stopped_at      timestamptz,
    state_since     timestamptz      NOT NULL
);
CREATE UNIQUE INDEX instances_name ON instances (lower(name));
CREATE INDEX instances_group ON instances (group_name);
CREATE INDEX instances_root ON instances (root_id);

CREATE TABLE crash_reports (
    id            text PRIMARY KEY,
    instance_id   text        NOT NULL,
    instance_name text        NOT NULL,
    group_name    text        NOT NULL,
    root_id       text,
    exit_code     integer,
    reason        text,
    log_tail      jsonb       NOT NULL,
    at            timestamptz NOT NULL
);
CREATE INDEX crash_reports_instance ON crash_reports (instance_id, at DESC);
CREATE INDEX crash_reports_at ON crash_reports (at DESC);

CREATE TABLE templates (
    name           text PRIMARY KEY,
    scope          text        NOT NULL,
    parent         text REFERENCES templates,
    storage        text        NOT NULL,
    description    text,
    active_version integer,
    exclusions     jsonb       NOT NULL DEFAULT '[]',
    variables      jsonb       NOT NULL DEFAULT '{}',
    created_at     timestamptz NOT NULL
);

CREATE TABLE template_versions (
    template   text        NOT NULL REFERENCES templates ON DELETE CASCADE,
    version    integer     NOT NULL,
    sha256     text        NOT NULL,
    size_bytes bigint      NOT NULL,
    files      integer     NOT NULL,
    source     text,
    note       text,
    created_by text,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (template, version)
);

CREATE TABLE player_sessions (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    uuid            uuid        NOT NULL,
    name            text        NOT NULL,
    proxy_id        text,
    proxy_name      text,
    last_server     text,
    connected_at    timestamptz NOT NULL,
    disconnected_at timestamptz
);
CREATE INDEX player_sessions_uuid ON player_sessions (uuid, connected_at DESC);
CREATE INDEX player_sessions_name ON player_sessions (lower(name), connected_at DESC);
CREATE INDEX player_sessions_open ON player_sessions (connected_at) WHERE disconnected_at IS NULL;

-- step 15 = raw samples, 300 and 3600 = averages.
CREATE TABLE metrics (
    subject_type text        NOT NULL,
    subject_id   text        NOT NULL,
    step         integer     NOT NULL,
    at           timestamptz NOT NULL,
    cpu          double precision,
    memory_mb    double precision,
    heap_mb      double precision,
    disk_mb      double precision,
    rx           double precision,
    tx           double precision,
    players      double precision,
    tps          double precision,
    PRIMARY KEY (subject_type, subject_id, step, at)
);
CREATE INDEX metrics_retention ON metrics (step, at);

CREATE TABLE alerts (
    id           text PRIMARY KEY,
    rule         text        NOT NULL,
    severity     text        NOT NULL,
    subject_type text        NOT NULL,
    subject_id   text        NOT NULL,
    subject_name text        NOT NULL,
    message      text        NOT NULL,
    opened_at    timestamptz NOT NULL,
    resolved_at  timestamptz
);
CREATE UNIQUE INDEX alerts_open ON alerts (rule, subject_id) WHERE resolved_at IS NULL;
CREATE INDEX alerts_opened ON alerts (opened_at DESC);

CREATE TABLE users (
    id            text PRIMARY KEY,
    username      text        NOT NULL,
    display_name  text,
    password_hash text        NOT NULL,
    enabled       boolean     NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL,
    last_login_at timestamptz
);
CREATE UNIQUE INDEX users_username ON users (lower(username));

CREATE TABLE roles (
    name        text PRIMARY KEY,
    description text,
    permissions jsonb   NOT NULL,
    builtin     boolean NOT NULL DEFAULT false
);

CREATE TABLE user_roles (
    user_id   text NOT NULL REFERENCES users ON DELETE CASCADE,
    role_name text NOT NULL REFERENCES roles,
    PRIMARY KEY (user_id, role_name)
);

-- Only SHA-256 digests of the random secrets are stored.
CREATE TABLE sessions (
    id           text PRIMARY KEY,
    token_hash   text        NOT NULL UNIQUE,
    user_id      text        NOT NULL REFERENCES users ON DELETE CASCADE,
    user_agent   text,
    ip           text,
    created_at   timestamptz NOT NULL,
    last_seen_at timestamptz NOT NULL,
    expires_at   timestamptz NOT NULL
);
CREATE INDEX sessions_user ON sessions (user_id);

CREATE TABLE api_tokens (
    id           text PRIMARY KEY,
    name         text        NOT NULL,
    token_hash   text        NOT NULL UNIQUE,
    user_id      text        NOT NULL REFERENCES users ON DELETE CASCADE,
    scopes       jsonb       NOT NULL,
    allowed_ips  jsonb       NOT NULL,
    created_at   timestamptz NOT NULL,
    expires_at   timestamptz,
    last_used_at timestamptz,
    revoked_at   timestamptz
);
CREATE INDEX api_tokens_user ON api_tokens (user_id);

-- Append only. No foreign keys, so entries outlive what they describe.
CREATE TABLE audit_log (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at         timestamptz NOT NULL,
    actor      text        NOT NULL,
    actor_type text        NOT NULL,
    ip         text,
    action     text        NOT NULL,
    target     text,
    success    boolean     NOT NULL,
    details    jsonb       NOT NULL DEFAULT '{}'
);
CREATE INDEX audit_log_actor ON audit_log (actor, id DESC);

CREATE TABLE settings (
    key        text PRIMARY KEY,
    value      text        NOT NULL,
    encrypted  boolean     NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL
);

CREATE TABLE modules (
    id      text PRIMARY KEY,
    enabled boolean NOT NULL,
    config  jsonb   NOT NULL DEFAULT '{}'
);

-- Document storage for modules.
CREATE TABLE module_data (
    module     text        NOT NULL,
    collection text        NOT NULL,
    key        text        NOT NULL,
    value      jsonb       NOT NULL,
    updated_at timestamptz NOT NULL,
    PRIMARY KEY (module, collection, key)
);

INSERT INTO roles (name, description, permissions, builtin) VALUES
    ('administrator', 'Full access to every function', '["*"]', true),
    ('operator', 'Runs the network but cannot manage accounts or modules',
     '["system.read","roots.*","groups.*","instances.*","templates.*","players.*","monitoring.read","modules.read"]', true),
    ('support', 'Helps players: sees servers and consoles, moves and kicks players',
     '["system.read","groups.read","instances.read","instances.console","players.*","monitoring.read"]', true),
    ('viewer', 'Read-only access',
     '["system.read","roots.read","groups.read","instances.read","templates.read","players.read","monitoring.read"]', true);
