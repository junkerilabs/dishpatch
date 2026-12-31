-- For the foreign key below; printers number a few for each location.
ALTER TABLE printers ADD CONSTRAINT uq_printers_tenant_id_id UNIQUE (tenant_id, id);

-- The kitchen stations a printer prints for (KAN-389). A printer without a row here prints whole
-- orders, as before. A removed station keeps its rows, and printing leaves them out.
CREATE TABLE printer_stations (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    printer_id uuid        NOT NULL,
    station_id uuid        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_printer_stations PRIMARY KEY (id),
    CONSTRAINT uq_printer_stations_tenant_id_printer_id_station_id
        UNIQUE (tenant_id, printer_id, station_id),
    CONSTRAINT fk_printer_stations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_printer_stations_tenant_id_printer_id FOREIGN KEY (tenant_id, printer_id)
        REFERENCES printers (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_printer_stations_tenant_id_station_id FOREIGN KEY (tenant_id, station_id)
        REFERENCES kitchen_stations (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_printer_stations_set_updated_at
    BEFORE UPDATE ON printer_stations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign key to stations.
CREATE INDEX ix_printer_stations_tenant_id_station_id ON printer_stations (tenant_id, station_id);

CALL isolate_tenant_rows('printer_stations');

-- The stations whose part of an order a job printed, with their names then, such as
-- "Grill, Fryer". Empty for a whole order.
ALTER TABLE print_jobs
    ADD COLUMN station_names text,
    ADD CONSTRAINT ck_print_jobs_station_names
        CHECK (station_names IS NULL OR document = 'KITCHEN_TICKET') NOT VALID;
