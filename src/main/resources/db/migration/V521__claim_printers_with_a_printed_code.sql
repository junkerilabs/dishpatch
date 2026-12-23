-- Printer claims (KAN-269). A printer added by CPU id stays unclaimed until someone at the printer
-- types in the code it prints, so knowing another restaurant's CPU id is no longer enough to take
-- its printer, and adding one no longer tells anyone whether another restaurant has it.
--
-- Only claimed printers get jobs and status updates. Any number of restaurants may have an
-- unclaimed row for the same CPU id; one claimed row per CPU id is allowed, and one row per
-- restaurant.
ALTER TABLE printers
    ADD COLUMN claimed_at            timestamptz,
    -- The newest printed code, hashed with the application's password encoder (bcrypt), so a copy
    -- of the table can't be searched for an 8-digit code; cleared once claimed or used up.
    ADD COLUMN claim_code_hash       text,
    ADD COLUMN claim_code_expires_at timestamptz,
    -- Wrong codes typed for the current code; the code stops working after five.
    ADD COLUMN claim_attempts        integer NOT NULL DEFAULT 0;

-- Printers added before this change were set up by hand during testing; they stay in use.
UPDATE printers SET claimed_at = created_at;

ALTER TABLE printers DROP CONSTRAINT uq_printers_cpu_id;
ALTER TABLE printers ADD CONSTRAINT uq_printers_tenant_id_cpu_id UNIQUE (tenant_id, cpu_id);
ALTER TABLE printers ADD CONSTRAINT ck_printers_claim_code_hash
    CHECK (char_length(claim_code_hash) BETWEEN 1 AND 255);
ALTER TABLE printers ADD CONSTRAINT ck_printers_claim_code
    CHECK ((claim_code_hash IS NULL) = (claim_code_expires_at IS NULL));
ALTER TABLE printers ADD CONSTRAINT ck_printers_claim_attempts
    CHECK (claim_attempts BETWEEN 0 AND 5);
-- A printer's messages name only the printer, so one claimed row per CPU id across tenants.
CREATE UNIQUE INDEX uq_printers_claimed_cpu_id ON printers (cpu_id) WHERE claimed_at IS NOT NULL;
