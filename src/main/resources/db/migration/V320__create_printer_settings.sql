-- Printer settings (KAN-140): how each location prints. A location with no row prints with the
-- defaults, so the row is created on the first change.

CREATE TABLE printer_settings (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    location_id     uuid        NOT NULL,
    auto_print      text        NOT NULL,
    -- 0 turns that document off.
    customer_copies integer     NOT NULL,
    kitchen_copies  integer     NOT NULL,
    charset         text        NOT NULL,
    -- The printer's ESC t table number for Windows-1252.
    code_table      integer     NOT NULL,
    -- The customer receipt options, as the application validates them.
    receipt         jsonb       NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_printer_settings PRIMARY KEY (id),
    CONSTRAINT fk_printer_settings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_printer_settings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_printer_settings_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_printer_settings_auto_print CHECK (auto_print IN ('OFF', 'ON_PLACED', 'ON_ACCEPTED')),
    CONSTRAINT ck_printer_settings_customer_copies CHECK (customer_copies BETWEEN 0 AND 5),
    CONSTRAINT ck_printer_settings_kitchen_copies CHECK (kitchen_copies BETWEEN 0 AND 5),
    CONSTRAINT ck_printer_settings_charset CHECK (charset IN ('ASCII', 'WINDOWS_1252')),
    CONSTRAINT ck_printer_settings_code_table CHECK (code_table BETWEEN 0 AND 255),
    CONSTRAINT ck_printer_settings_receipt CHECK (jsonb_typeof(receipt) = 'object'),
    CONSTRAINT ck_printer_settings_version CHECK (version >= 0)
);
CREATE TRIGGER trg_printer_settings_set_updated_at
    BEFORE UPDATE ON printer_settings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
