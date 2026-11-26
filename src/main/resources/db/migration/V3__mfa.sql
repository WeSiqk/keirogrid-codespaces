CREATE TABLE mfa_credentials (
    user_id uuid PRIMARY KEY REFERENCES users(id),
    encrypted_secret bytea NOT NULL CHECK(octet_length(encrypted_secret) BETWEEN 16 AND 256),
    nonce bytea NOT NULL CHECK(octet_length(nonce)=12),
    key_id varchar(48) NOT NULL,
    enabled_at timestamptz,
    last_accepted_step bigint NOT NULL DEFAULT -1,
    setup_token_hash char(64),
    setup_expires_at timestamptz,
    setup_attempts integer NOT NULL DEFAULT 0 CHECK(setup_attempts BETWEEN 0 AND 5),
    version bigint NOT NULL DEFAULT 0,
    CHECK ((enabled_at IS NULL AND setup_token_hash IS NOT NULL AND setup_expires_at IS NOT NULL)
        OR (enabled_at IS NOT NULL AND setup_token_hash IS NULL AND setup_expires_at IS NULL))
);
CREATE TABLE mfa_recovery_codes (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES mfa_credentials(user_id),
    code_digest char(64) NOT NULL CHECK(code_digest ~ '^[a-f0-9]{64}$'),
    used_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(user_id,code_digest)
);
REVOKE ALL ON mfa_credentials,mfa_recovery_codes FROM PUBLIC;
GRANT SELECT,INSERT,UPDATE,DELETE ON mfa_credentials,mfa_recovery_codes TO keirogrid_runtime;
ALTER TABLE mail_jobs DROP CONSTRAINT mail_jobs_template_code_check;
ALTER TABLE mail_jobs ADD CONSTRAINT mail_jobs_template_code_check
    CHECK(template_code IN ('REGISTRATION','PASSWORD_RESET','PASSWORD_CHANGED','MFA_CHANGED'));
