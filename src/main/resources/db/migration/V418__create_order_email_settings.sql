-- Order status emails (KAN-106): which status changes each location emails its customers about,
-- and the reply-to address on them; and the signed-in customers who turned the optional order
-- updates off. A location or customer with no row gets the defaults: every update on.
CREATE TABLE location_email_settings (
    id                     uuid        NOT NULL,
    tenant_id              uuid        NOT NULL,
    location_id            uuid        NOT NULL,
    order_confirmed        boolean     NOT NULL DEFAULT true,
    order_ready            boolean     NOT NULL DEFAULT true,
    order_out_for_delivery boolean     NOT NULL DEFAULT true,
    order_cancelled        boolean     NOT NULL DEFAULT true,
    -- Where customers' replies go; empty means the sender's own address.
    reply_to               text,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    version                bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_location_email_settings PRIMARY KEY (id),
    CONSTRAINT fk_location_email_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_email_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_location_email_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_location_email_settings_reply_to CHECK (length(reply_to) BETWEEN 3 AND 254)
);

CREATE TRIGGER trg_location_email_settings_set_updated_at
    BEFORE UPDATE ON location_email_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE customer_email_preferences (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    user_id       uuid        NOT NULL,
    -- Status updates on orders after the confirmation. Confirmations, cancellations and refunds are
    -- always sent, because they change what the customer pays or gets.
    order_updates boolean     NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_customer_email_preferences PRIMARY KEY (id),
    CONSTRAINT fk_customer_email_preferences_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_customer_email_preferences_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_customer_email_preferences_tenant_id_user_id UNIQUE (tenant_id, user_id)
);

CREATE TRIGGER trg_customer_email_preferences_set_updated_at
    BEFORE UPDATE ON customer_email_preferences
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
