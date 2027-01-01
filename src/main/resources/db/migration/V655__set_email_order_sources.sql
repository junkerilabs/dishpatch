-- KAN-444: what the program that reads a location's order emails does with each place they come
-- from. Without a row it does nothing with them.
CREATE TABLE email_order_sources (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    channel     text        NOT NULL,
    mode        text        NOT NULL,
    -- When the mode was last changed. Orders from before it went live are somebody else's.
    since       timestamptz NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_email_order_sources PRIMARY KEY (id),
    CONSTRAINT uq_email_order_sources_tenant_id_location_id_channel
        UNIQUE (tenant_id, location_id, channel),
    CONSTRAINT fk_email_order_sources_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_email_order_sources_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_email_order_sources_channel
        CHECK (channel IN ('OTHER_WEBSITE', 'GRUBHUB', 'DOORDASH')),
    CONSTRAINT ck_email_order_sources_mode CHECK (mode IN ('OFF', 'LIST_ONLY', 'LIVE'))
);

CREATE TRIGGER trg_email_order_sources_set_updated_at
    BEFORE UPDATE ON email_order_sources
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('email_order_sources');
