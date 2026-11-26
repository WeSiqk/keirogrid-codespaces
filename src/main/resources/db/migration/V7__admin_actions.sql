CREATE TABLE admin_actions (
    id uuid PRIMARY KEY,
    actor_id uuid NOT NULL REFERENCES users(id),
    target_id uuid NOT NULL,
    action varchar(40) NOT NULL CHECK(action IN ('USER_BLOCKED','USER_RESTORED','DEMO_JOB_RETRIED')),
    reason varchar(500) NOT NULL CHECK(length(reason) BETWEEN 3 AND 500),
    request_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX admin_actions_target_idx ON admin_actions(target_id,created_at DESC);
REVOKE ALL ON admin_actions FROM PUBLIC;
GRANT SELECT,INSERT ON admin_actions TO keirogrid_runtime;
