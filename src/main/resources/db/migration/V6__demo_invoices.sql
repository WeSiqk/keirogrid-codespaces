CREATE TABLE invoices (
    id uuid PRIMARY KEY,
    merchant_id uuid NOT NULL REFERENCES merchants(id),
    store_id uuid NOT NULL,
    mode varchar(8) NOT NULL DEFAULT 'DEMO' CHECK(mode='DEMO'),
    external_order_id varchar(100) NOT NULL CHECK(length(external_order_id)>0),
    title varchar(120) NOT NULL CHECK(length(title)>0),
    description varchar(1000) NOT NULL DEFAULT '',
    asset_code varchar(20) NOT NULL DEFAULT 'DEMO_USDT' CHECK(asset_code='DEMO_USDT'),
    amount numeric(30,6) NOT NULL CHECK(amount>0 AND amount<=1000000),
    status varchar(16) NOT NULL DEFAULT 'OPEN' CHECK(status IN ('OPEN','PENDING','PAID','FAILED','EXPIRED','CANCELLED')),
    expires_at timestamptz NOT NULL,
    public_token_hash char(64) NOT NULL UNIQUE CHECK(public_token_hash ~ '^[a-f0-9]{64}$'),
    encrypted_public_token bytea NOT NULL CHECK(octet_length(encrypted_public_token) BETWEEN 16 AND 512),
    token_nonce bytea NOT NULL CHECK(octet_length(token_nonce)=12),
    token_key_id varchar(48) NOT NULL,
    version bigint NOT NULL DEFAULT 1 CHECK(version>0),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    UNIQUE(merchant_id,id),
    UNIQUE(store_id,mode,external_order_id),
    FOREIGN KEY(merchant_id,store_id) REFERENCES stores(merchant_id,id)
);
CREATE INDEX invoices_merchant_time_idx ON invoices(merchant_id,created_at DESC,id);
CREATE INDEX invoices_merchant_status_time_idx ON invoices(merchant_id,status,created_at DESC);
CREATE INDEX invoices_expiry_idx ON invoices(expires_at,id) WHERE status='OPEN';
CREATE TABLE invoice_events (
    id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL,
    merchant_id uuid NOT NULL,
    event_id uuid NOT NULL UNIQUE,
    event_type varchar(40) NOT NULL CHECK(event_type IN ('CREATED','DETECTED','PAYMENT_CONFIRMED','PAYMENT_FAILED','EXPIRED','CANCELLED')),
    old_status varchar(16),
    new_status varchar(16) NOT NULL,
    actor_id uuid,
    occurred_at timestamptz NOT NULL,
    version_after bigint NOT NULL,
    FOREIGN KEY(merchant_id,invoice_id) REFERENCES invoices(merchant_id,id),
    UNIQUE(invoice_id,version_after)
);
CREATE TABLE idempotency_records (
    id uuid PRIMARY KEY,
    merchant_id uuid NOT NULL REFERENCES merchants(id),
    operation varchar(32) NOT NULL,
    key varchar(128) NOT NULL,
    request_hash char(64) NOT NULL CHECK(request_hash ~ '^[a-f0-9]{64}$'),
    resource_id uuid NOT NULL,
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    UNIQUE(merchant_id,operation,key),
    FOREIGN KEY(merchant_id,resource_id) REFERENCES invoices(merchant_id,id)
);
CREATE INDEX idempotency_expiry_idx ON idempotency_records(expires_at);
CREATE TABLE demo_jobs (
    id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL UNIQUE REFERENCES invoices(id),
    scenario varchar(8) NOT NULL CHECK(scenario IN ('PAID','FAILED')),
    status varchar(16) NOT NULL DEFAULT 'READY' CHECK(status IN ('READY','CLAIMED','COMPLETED','FAILED')),
    due_at timestamptz NOT NULL,
    lease_until timestamptz,
    lease_owner uuid,
    attempts integer NOT NULL DEFAULT 0 CHECK(attempts>=0),
    last_error_code varchar(40)
);
CREATE INDEX demo_jobs_due_idx ON demo_jobs(due_at,id) WHERE status IN ('READY','CLAIMED');
CREATE FUNCTION enforce_demo_invoice_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.id,NEW.merchant_id,NEW.store_id,NEW.mode,NEW.external_order_id,NEW.title,NEW.description,
           NEW.asset_code,NEW.amount,NEW.expires_at,NEW.public_token_hash,NEW.encrypted_public_token,
           NEW.token_nonce,NEW.token_key_id,NEW.created_at)
       IS DISTINCT FROM
       ROW(OLD.id,OLD.merchant_id,OLD.store_id,OLD.mode,OLD.external_order_id,OLD.title,OLD.description,
           OLD.asset_code,OLD.amount,OLD.expires_at,OLD.public_token_hash,OLD.encrypted_public_token,
           OLD.token_nonce,OLD.token_key_id,OLD.created_at) THEN
        RAISE EXCEPTION 'Immutable demo invoice fields' USING ERRCODE='23514';
    END IF;
    IF NEW.version<>OLD.version+1 OR NOT (
        (OLD.status='OPEN' AND NEW.status IN ('PENDING','EXPIRED','CANCELLED'))
        OR (OLD.status='PENDING' AND NEW.status IN ('PAID','FAILED'))
    ) THEN
        RAISE EXCEPTION 'Invalid demo invoice transition' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER demo_invoice_state_guard BEFORE UPDATE ON invoices FOR EACH ROW EXECUTE FUNCTION enforce_demo_invoice_update();
REVOKE ALL ON FUNCTION enforce_demo_invoice_update() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION enforce_demo_invoice_update() TO keirogrid_runtime;
REVOKE ALL ON invoices,invoice_events,idempotency_records,demo_jobs FROM PUBLIC;
GRANT SELECT,INSERT,UPDATE ON invoices,demo_jobs TO keirogrid_runtime;
GRANT SELECT,INSERT ON invoice_events TO keirogrid_runtime;
GRANT SELECT,INSERT,UPDATE,DELETE ON idempotency_records TO keirogrid_runtime;
