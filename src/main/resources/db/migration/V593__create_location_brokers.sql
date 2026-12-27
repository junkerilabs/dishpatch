-- A location's own printer broker (KAN-210). A location with no row prints through the platform's
-- broker. A row is written only after a connection test passed, and deleting it goes back to the
-- platform's broker.

CREATE TABLE location_brokers (
    id                 uuid        NOT NULL,
    tenant_id          uuid        NOT NULL,
    location_id        uuid        NOT NULL,
    host               text        NOT NULL,
    port               integer     NOT NULL,
    tls                boolean     NOT NULL,
    username           text        NOT NULL,
    -- A Tink ciphertext (KAN-143), with the tenant and location as associated data.
    password_encrypted text        NOT NULL,
    -- Where the location's printers report on jobs, and where they send heartbeats.
    reply_topic        text        NOT NULL,
    heartbeat_topic    text        NOT NULL,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    version            bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_location_brokers PRIMARY KEY (id),
    CONSTRAINT fk_location_brokers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_location_brokers_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_location_brokers_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_location_brokers_host CHECK (length(host) BETWEEN 1 AND 253),
    CONSTRAINT ck_location_brokers_port CHECK (port BETWEEN 1 AND 65535),
    CONSTRAINT ck_location_brokers_username CHECK (length(username) BETWEEN 1 AND 100),
    CONSTRAINT ck_location_brokers_reply_topic CHECK (length(reply_topic) BETWEEN 1 AND 100),
    CONSTRAINT ck_location_brokers_heartbeat_topic
        CHECK (length(heartbeat_topic) BETWEEN 1 AND 100),
    CONSTRAINT ck_location_brokers_version CHECK (version >= 0)
);
-- A printer's message is recorded only from the broker its location uses.
CREATE INDEX ix_location_brokers_location_id ON location_brokers (location_id);
CREATE TRIGGER trg_location_brokers_set_updated_at
    BEFORE UPDATE ON location_brokers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
CALL isolate_tenant_rows('location_brokers');
