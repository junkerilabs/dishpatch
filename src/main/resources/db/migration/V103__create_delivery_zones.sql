-- Delivery zones of a location (KAN-79). A zone is a radius around the location's point or a
-- drawn area, and may set its own delivery fee and minimum order; when it does not, the
-- location's own values apply. PostGIS answers whether a point is inside: ST_DWithin on geography
-- for a radius in metres, ST_Covers for an area, so a point on the edge counts as inside.
CREATE TABLE delivery_zones (
    id               uuid                    NOT NULL,
    tenant_id        uuid                    NOT NULL,
    location_id      uuid                    NOT NULL,
    name             text                    NOT NULL,
    kind             text                    NOT NULL,
    radius_meters    integer,
    area             geometry(Polygon, 4326),
    delivery_fee     numeric(12, 2),
    min_order_amount numeric(12, 2),
    created_at       timestamptz             NOT NULL DEFAULT now(),
    updated_at       timestamptz             NOT NULL DEFAULT now(),
    version          bigint                  NOT NULL DEFAULT 0,
    CONSTRAINT pk_delivery_zones PRIMARY KEY (id),
    CONSTRAINT fk_delivery_zones_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_delivery_zones_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_delivery_zones_location_id_name UNIQUE (location_id, name),
    CONSTRAINT ck_delivery_zones_name CHECK (length(btrim(name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_delivery_zones_kind CHECK (kind IN ('RADIUS', 'AREA')),
    -- A radius zone has a radius and no area; an area zone has a valid area and no radius.
    CONSTRAINT ck_delivery_zones_shape CHECK (
        (kind = 'RADIUS' AND radius_meters BETWEEN 1 AND 100000 AND area IS NULL)
        OR (kind = 'AREA' AND area IS NOT NULL AND ST_IsValid(area) AND radius_meters IS NULL)),
    CONSTRAINT ck_delivery_zones_delivery_fee CHECK (delivery_fee >= 0),
    CONSTRAINT ck_delivery_zones_min_order_amount CHECK (min_order_amount >= 0),
    CONSTRAINT ck_delivery_zones_version CHECK (version >= 0)
);

CREATE TRIGGER trg_delivery_zones_set_updated_at
    BEFORE UPDATE ON delivery_zones
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- A location's zones; also serves the foreign key.
CREATE INDEX ix_delivery_zones_tenant_id_location_id ON delivery_zones (tenant_id, location_id);
-- Area checks.
CREATE INDEX ix_delivery_zones_area ON delivery_zones USING gist (area);
