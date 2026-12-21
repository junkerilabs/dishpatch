-- Print jobs (KAN-141): every document sent to a printer, with how it ended, so staff can see
-- whether an order printed and reprint it. The printer's name is copied so the history survives
-- the printer's removal.

CREATE TABLE print_jobs (
    id           uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    location_id  uuid        NOT NULL,
    -- Empty for a test page.
    order_id     uuid,
    printer_id   uuid        NOT NULL,
    printer_name text        NOT NULL,
    document     text        NOT NULL,
    reason       text        NOT NULL,
    -- The staff member who asked; empty for automatic printing.
    requested_by uuid,
    outcome      text        NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_print_jobs PRIMARY KEY (id),
    CONSTRAINT fk_print_jobs_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_print_jobs_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_print_jobs_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_print_jobs_printer_name CHECK (length(btrim(printer_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_print_jobs_document CHECK (document IN ('KITCHEN_TICKET', 'CUSTOMER_RECEIPT', 'TEST_PAGE')),
    CONSTRAINT ck_print_jobs_reason CHECK (reason IN ('AUTOMATIC', 'REPRINT', 'TEST')),
    CONSTRAINT ck_print_jobs_outcome CHECK (
        outcome IN ('PRINTED', 'RECEIVED_NOT_PRINTED', 'TIMED_OUT', 'DISCARDED', 'NOT_RECEIVED')),
    CONSTRAINT ck_print_jobs_order_id CHECK ((order_id IS NULL) = (document = 'TEST_PAGE'))
);
CREATE INDEX ix_print_jobs_tenant_id_location_id ON print_jobs (tenant_id, location_id);
CREATE INDEX ix_print_jobs_tenant_id_order_id ON print_jobs (tenant_id, order_id, created_at DESC);
CREATE TRIGGER trg_print_jobs_set_updated_at
    BEFORE UPDATE ON print_jobs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
