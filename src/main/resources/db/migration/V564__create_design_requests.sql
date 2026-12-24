-- Design changes a restaurant's owner asks Dishpatch for (KAN-312). A request is open until an
-- operator marks it done. sent_by keeps the owner's name as it was, so the request still says who
-- sent it after that owner leaves.
CREATE TABLE design_requests (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    note       text        NOT NULL,
    sent_by    text        NOT NULL,
    done_at    timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_design_requests PRIMARY KEY (id),
    CONSTRAINT fk_design_requests_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT ck_design_requests_note CHECK (length(note) BETWEEN 1 AND 2000)
);

CREATE TRIGGER trg_design_requests_set_updated_at
    BEFORE UPDATE ON design_requests
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- One restaurant's requests, newest first; also serves the foreign key.
CREATE INDEX ix_design_requests_tenant_id_created_at ON design_requests (tenant_id, created_at);

-- One restaurant's open requests, counted before each new one.
CREATE INDEX ix_design_requests_tenant_id_done_at ON design_requests (tenant_id, done_at);

-- Every restaurant's open requests, oldest first.
CREATE INDEX ix_design_requests_done_at_created_at ON design_requests (done_at, created_at);
