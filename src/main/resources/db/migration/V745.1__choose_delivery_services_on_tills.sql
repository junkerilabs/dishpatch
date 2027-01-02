-- The delivery services that a location's tills have a button for: none until a manager switches
-- one on. One that is switched off keeps its row, so the list's version only grows.
CREATE TABLE till_delivery_services (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    service     text        NOT NULL,
    shown       boolean     NOT NULL,
    version     bigint      NOT NULL DEFAULT 0,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_till_delivery_services PRIMARY KEY (id),
    CONSTRAINT uq_till_delivery_services_tenant_id_location_id_service
        UNIQUE (tenant_id, location_id, service),
    CONSTRAINT fk_till_delivery_services_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_till_delivery_services_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_till_delivery_services_service
        CHECK (service IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS'))
);

CREATE TRIGGER trg_till_delivery_services_set_updated_at
    BEFORE UPDATE ON till_delivery_services
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('till_delivery_services');

-- Until now every till had all three. Where one was used, it stays.
INSERT INTO till_delivery_services (id, tenant_id, location_id, service, shown)
SELECT gen_random_uuid(), used.tenant_id, used.location_id, used.provider, true
  FROM (SELECT DISTINCT tenant_id, location_id, provider
          FROM payments
         WHERE provider IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS')) used;
