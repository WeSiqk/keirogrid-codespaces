CREATE TABLE stores (
    id uuid PRIMARY KEY,
    merchant_id uuid NOT NULL REFERENCES merchants(id),
    name varchar(100) NOT NULL CHECK(length(name)>=2),
    description varchar(500) NOT NULL DEFAULT '',
    website_url varchar(2048),
    support_email varchar(254) NOT NULL,
    status varchar(20) NOT NULL DEFAULT 'ACTIVE' CHECK(status IN ('ACTIVE','ARCHIVED','SUSPENDED')),
    version bigint NOT NULL DEFAULT 0 CHECK(version>=0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(merchant_id,id)
);
CREATE INDEX stores_merchant_time_idx ON stores(merchant_id,created_at DESC,id);
REVOKE ALL ON stores FROM PUBLIC;
GRANT SELECT,INSERT,UPDATE ON stores TO keirogrid_runtime;
