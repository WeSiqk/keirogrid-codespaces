CREATE TABLE support_tickets (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL REFERENCES users(id),
    subject varchar(120) NOT NULL CHECK (length(btrim(subject)) BETWEEN 3 AND 120),
    category varchar(20) NOT NULL CHECK (category IN ('QUESTION','COMPLAINT','PAYMENT','ACCOUNT','OTHER')),
    status varchar(24) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','IN_PROGRESS','WAITING_CUSTOMER','RESOLVED')),
    version bigint NOT NULL DEFAULT 1 CHECK (version > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX support_owner_updated_idx ON support_tickets(owner_id,updated_at DESC,id);
CREATE INDEX support_status_updated_idx ON support_tickets(status,updated_at DESC,id);

CREATE TABLE support_messages (
    id uuid PRIMARY KEY,
    ticket_id uuid NOT NULL REFERENCES support_tickets(id),
    sender_id uuid NOT NULL REFERENCES users(id),
    from_support boolean NOT NULL,
    body varchar(4000) NOT NULL CHECK (length(btrim(body)) BETWEEN 1 AND 4000),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX support_messages_thread_idx ON support_messages(ticket_id,created_at,id);
REVOKE ALL ON support_tickets,support_messages FROM PUBLIC;
GRANT SELECT,INSERT ON support_tickets,support_messages TO keirogrid_runtime;
GRANT UPDATE(status,version,updated_at) ON support_tickets TO keirogrid_runtime;
