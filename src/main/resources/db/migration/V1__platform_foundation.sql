CREATE TABLE platform_metadata (
    name varchar(64) PRIMARY KEY,
    value varchar(255) NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);

INSERT INTO platform_metadata (name, value) VALUES ('processing_mode', 'DEMO');

-- Foundation only. Identity/merchant/invoice tables arrive with their working features.
CREATE TABLE audit_events (
    id uuid PRIMARY KEY,
    occurred_at timestamptz NOT NULL,
    actor_id uuid,
    merchant_id uuid,
    action varchar(80) NOT NULL,
    target_type varchar(40) NOT NULL,
    target_id uuid,
    result varchar(20) NOT NULL CHECK (result IN ('SUCCESS', 'DENIED', 'FAILURE')),
    reason_code varchar(80),
    request_id uuid NOT NULL,
    redacted_metadata jsonb NOT NULL DEFAULT '{}'::jsonb,
    CHECK (jsonb_typeof(redacted_metadata) = 'object'),
    CHECK (octet_length(redacted_metadata::text) <= 8192)
);

CREATE INDEX audit_events_time_idx ON audit_events (occurred_at DESC, id);
CREATE INDEX audit_events_actor_time_idx ON audit_events (actor_id, occurred_at DESC);

REVOKE ALL ON platform_metadata, audit_events FROM PUBLIC;
GRANT USAGE ON SCHEMA keirogrid TO keirogrid_runtime;
GRANT SELECT ON platform_metadata TO keirogrid_runtime;
GRANT SELECT, INSERT ON audit_events TO keirogrid_runtime;
-- No general default table grants: each new migration grants only required operations.
