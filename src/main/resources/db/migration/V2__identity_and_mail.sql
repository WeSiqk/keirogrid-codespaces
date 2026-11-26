CREATE TABLE users (
    id uuid PRIMARY KEY,
    email_original varchar(254) NOT NULL,
    email_normalized varchar(254) NOT NULL UNIQUE,
    password_hash varchar(255) NOT NULL,
    display_name varchar(100) NOT NULL,
    global_role varchar(20) NOT NULL DEFAULT 'USER' CHECK (global_role IN ('USER','ADMIN')),
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','BLOCKED','CLOSED')),
    email_verified_at timestamptz NOT NULL,
    security_version bigint NOT NULL DEFAULT 1 CHECK (security_version > 0),
    mfa_enabled boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE merchants (
    id uuid PRIMARY KEY,
    owner_user_id uuid NOT NULL UNIQUE REFERENCES users(id),
    display_name varchar(100) NOT NULL,
    description varchar(1000) NOT NULL DEFAULT '',
    contact_email varchar(254) NOT NULL,
    locale varchar(16) NOT NULL DEFAULT 'ru',
    timezone varchar(64) NOT NULL DEFAULT 'Europe/Minsk',
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','SUSPENDED')),
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE registration_requests (
    id uuid PRIMARY KEY,
    email_original varchar(254) NOT NULL,
    email_normalized varchar(254) NOT NULL UNIQUE,
    generation bigint NOT NULL CHECK (generation > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    last_sent_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    completed_at timestamptz
);
CREATE TABLE auth_tokens (
    id uuid PRIMARY KEY,
    user_id uuid REFERENCES users(id),
    registration_id uuid REFERENCES registration_requests(id),
    purpose varchar(24) NOT NULL CHECK (purpose IN ('REGISTRATION','PASSWORD_RESET')),
    token_hash char(64) NOT NULL UNIQUE CHECK (token_hash ~ '^[a-f0-9]{64}$'),
    generation bigint NOT NULL CHECK (generation > 0),
    expires_at timestamptz NOT NULL,
    consumed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((purpose='REGISTRATION' AND registration_id IS NOT NULL AND user_id IS NULL)
        OR (purpose='PASSWORD_RESET' AND user_id IS NOT NULL AND registration_id IS NULL))
);
CREATE INDEX auth_tokens_registration_idx ON auth_tokens(registration_id) WHERE consumed_at IS NULL;
CREATE INDEX auth_tokens_user_idx ON auth_tokens(user_id) WHERE consumed_at IS NULL;
CREATE INDEX auth_tokens_expiry_idx ON auth_tokens(expires_at);
CREATE TABLE mail_jobs (
    id uuid PRIMARY KEY,
    user_id uuid REFERENCES users(id),
    token_id uuid REFERENCES auth_tokens(id),
    template_code varchar(32) NOT NULL CHECK (template_code IN ('REGISTRATION','PASSWORD_RESET','PASSWORD_CHANGED')),
    encrypted_payload bytea,
    nonce bytea,
    key_id varchar(48),
    dedup_key varchar(128) NOT NULL UNIQUE,
    status varchar(16) NOT NULL DEFAULT 'READY' CHECK (status IN ('READY','CLAIMED','SENT','FAILED','EXPIRED')),
    due_at timestamptz NOT NULL DEFAULT now(),
    lease_until timestamptz,
    lease_owner uuid,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 6),
    expires_at timestamptz NOT NULL,
    last_error_code varchar(40),
    sent_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK ((status IN ('READY','CLAIMED') AND encrypted_payload IS NOT NULL AND nonce IS NOT NULL
        AND key_id IS NOT NULL AND octet_length(nonce)=12 AND octet_length(encrypted_payload) BETWEEN 16 AND 65552)
        OR (status IN ('SENT','FAILED','EXPIRED') AND encrypted_payload IS NULL AND nonce IS NULL AND key_id IS NULL))
);
CREATE INDEX mail_jobs_due_idx ON mail_jobs(due_at,id) WHERE status IN ('READY','CLAIMED');
REVOKE ALL ON users, merchants, registration_requests, auth_tokens, mail_jobs FROM PUBLIC;
GRANT SELECT,INSERT,UPDATE ON users, merchants, registration_requests, auth_tokens, mail_jobs TO keirogrid_runtime;
