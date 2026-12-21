-- Announcements a location shows in the storefront (KAN-78), such as a holiday menu. Text is
-- plain: it is stored as given and the client encodes it; a line break is the only formatting.
-- An announcement shows while it is published and inside its optional start and end times.
CREATE TABLE location_announcements (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    title       text,
    body        text,
    image_url   text,
    priority    integer     NOT NULL DEFAULT 0,
    published   boolean     NOT NULL DEFAULT true,
    starts_at   timestamptz,
    ends_at     timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_location_announcements PRIMARY KEY (id),
    CONSTRAINT fk_location_announcements_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_location_announcements_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_location_announcements_text CHECK (title IS NOT NULL OR body IS NOT NULL),
    CONSTRAINT ck_location_announcements_title CHECK (length(btrim(title)) BETWEEN 1 AND 100),
    CONSTRAINT ck_location_announcements_body CHECK (length(btrim(body)) BETWEEN 1 AND 1000),
    CONSTRAINT ck_location_announcements_image_url
        CHECK (image_url ~ '^https://' AND length(image_url) <= 2048),
    CONSTRAINT ck_location_announcements_priority CHECK (priority BETWEEN 0 AND 1000),
    CONSTRAINT ck_location_announcements_window CHECK (ends_at > starts_at),
    CONSTRAINT ck_location_announcements_version CHECK (version >= 0)
);

CREATE TRIGGER trg_location_announcements_set_updated_at
    BEFORE UPDATE ON location_announcements
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's announcements; also serves the foreign key.
CREATE INDEX ix_location_announcements_tenant_id_location_id
    ON location_announcements (tenant_id, location_id);
