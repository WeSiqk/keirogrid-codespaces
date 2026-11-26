CREATE TABLE email_change_requests (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id),
    old_email varchar(254) NOT NULL,
    new_email varchar(254) NOT NULL,
    new_email_normalized varchar(254) NOT NULL,
    security_version bigint NOT NULL CHECK(security_version>0),
    old_confirmed_at timestamptz,
    new_confirmed_at timestamptz,
    expires_at timestamptz NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','COMPLETED','SUPERSEDED','EXPIRED')),
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(id,user_id)
);
CREATE UNIQUE INDEX email_change_pending_user_idx ON email_change_requests(user_id) WHERE status='PENDING';
ALTER TABLE auth_tokens ADD COLUMN email_change_request_id uuid;
ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_email_change_owner_fk
    FOREIGN KEY(email_change_request_id,user_id) REFERENCES email_change_requests(id,user_id);
ALTER TABLE auth_tokens DROP CONSTRAINT auth_tokens_purpose_check;
ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_purpose_check
    CHECK(purpose IN ('REGISTRATION','PASSWORD_RESET','EMAIL_OLD','EMAIL_NEW'));
ALTER TABLE auth_tokens DROP CONSTRAINT auth_tokens_check;
ALTER TABLE auth_tokens ADD CONSTRAINT auth_tokens_check CHECK (
    (purpose='REGISTRATION' AND registration_id IS NOT NULL AND user_id IS NULL AND email_change_request_id IS NULL)
    OR (purpose='PASSWORD_RESET' AND user_id IS NOT NULL AND registration_id IS NULL AND email_change_request_id IS NULL)
    OR (purpose IN ('EMAIL_OLD','EMAIL_NEW') AND user_id IS NOT NULL AND registration_id IS NULL AND email_change_request_id IS NOT NULL)
);
ALTER TABLE mail_jobs DROP CONSTRAINT mail_jobs_template_code_check;
ALTER TABLE mail_jobs ADD CONSTRAINT mail_jobs_template_code_check
    CHECK(template_code IN ('REGISTRATION','PASSWORD_RESET','PASSWORD_CHANGED','MFA_CHANGED','EMAIL_OLD','EMAIL_NEW','EMAIL_CHANGED'));
CREATE INDEX auth_tokens_email_change_idx ON auth_tokens(email_change_request_id) WHERE consumed_at IS NULL;
REVOKE ALL ON email_change_requests FROM PUBLIC;
GRANT SELECT,INSERT,UPDATE ON email_change_requests TO keirogrid_runtime;
