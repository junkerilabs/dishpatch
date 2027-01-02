-- Who agreed to a restaurant's offers by email (KAN-514), by address, so that it holds with and
-- without an account. No row means that nobody at that address ever agreed.
CREATE TABLE offer_consents (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    email      text        NOT NULL,
    agreed     boolean     NOT NULL,
    -- The latest yes: when, and where it was given.
    agreed_at  timestamptz NOT NULL,
    agreed_via text        NOT NULL,
    -- The latest no, also kept after another yes.
    stopped_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_offer_consents PRIMARY KEY (id),
    CONSTRAINT fk_offer_consents_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_offer_consents_tenant_id_email UNIQUE (tenant_id, email),
    CONSTRAINT ck_offer_consents_email CHECK (email = lower(email) AND length(email) BETWEEN 3 AND 320),
    CONSTRAINT ck_offer_consents_agreed_via CHECK (agreed_via IN ('CHECKOUT', 'ACCOUNT', 'EMAIL_LINK')),
    CONSTRAINT ck_offer_consents_stopped CHECK (agreed OR stopped_at IS NOT NULL),
    CONSTRAINT ck_offer_consents_version CHECK (version >= 0)
);

CREATE TRIGGER trg_offer_consents_set_updated_at
    BEFORE UPDATE ON offer_consents
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('offer_consents');

-- The link at the foot of each offer email that stops them without signing in. Only the token's
-- hash is kept. Every email has its own, and all of them keep working.
CREATE TABLE offer_stop_links (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    email      text        NOT NULL,
    token_hash text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_offer_stop_links PRIMARY KEY (id),
    CONSTRAINT fk_offer_stop_links_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_offer_stop_links_tenant_id_token_hash UNIQUE (tenant_id, token_hash),
    CONSTRAINT ck_offer_stop_links_token_hash CHECK (length(token_hash) = 64)
);

CREATE TRIGGER trg_offer_stop_links_set_updated_at
    BEFORE UPDATE ON offer_stop_links
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_offer_stop_links_tenant_id_email ON offer_stop_links (tenant_id, email);

CALL isolate_tenant_rows('offer_stop_links');

-- The accounts that agreed before (V583). Their column stays, and is still written, so that the
-- release before this one reads the same choice.
INSERT INTO offer_consents (id, tenant_id, email, agreed, agreed_at, agreed_via)
SELECT uuidv7(), p.tenant_id, lower(u.email), true, p.updated_at, 'ACCOUNT'
  FROM customer_email_preferences p
  JOIN identity_user_directory u ON u.tenant_id = p.tenant_id AND u.user_id = p.user_id
 WHERE p.marketing_emails
   AND u.email IS NOT NULL;

-- The notification module's published read model (ADR 0002): who may get offers now.
CREATE VIEW notification_offer_readers WITH (security_invoker = true) AS
SELECT tenant_id, email, agreed_at
  FROM offer_consents
 WHERE agreed;

DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON notification_offer_readers FROM %I',
                   '${runtime_role}');
END
$$;
