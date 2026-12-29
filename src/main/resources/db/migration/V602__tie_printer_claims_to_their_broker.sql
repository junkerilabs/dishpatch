-- KAN-410: a printer's claim belongs to the broker its claim code was printed through.
-- claim_broker_id names the location's own broker (KAN-210), or is empty for the platform's, and
-- covers both a claim and a code that is still waiting to be typed in.
--
-- The foreign key takes the location too, so a printer can only name the broker its location uses
-- now, and a location can't go back to the platform's broker while a claim still names its own.
--
-- Both tables hold a few rows per location, so the checks and index builds take no time.
ALTER TABLE location_brokers
    ADD CONSTRAINT uq_location_brokers_tenant_id_location_id_id UNIQUE (tenant_id, location_id, id);
ALTER TABLE printers ADD COLUMN claim_broker_id uuid;

-- Printers of a location that uses its own broker now stay claimed, there.
UPDATE printers
   SET claim_broker_id = (SELECT b.id
                            FROM location_brokers b
                           WHERE b.tenant_id = printers.tenant_id
                             AND b.location_id = printers.location_id)
 WHERE claimed_at IS NOT NULL OR claim_code_hash IS NOT NULL;

-- A location on the platform's broker that had its own before: nothing says which broker a claim
-- made since then came through, so those printers are claimed again. Every other claim stays.
UPDATE printers
   SET claimed_at = NULL,
       claim_code_hash = NULL,
       claim_code_expires_at = NULL,
       claim_attempts = 0
 WHERE claim_broker_id IS NULL
   AND (claimed_at IS NOT NULL OR claim_code_hash IS NOT NULL)
   AND EXISTS (SELECT 1
                 FROM audit_events e
                WHERE e.tenant_id = printers.tenant_id
                  AND e.action = 'PRINTER_BROKER_CHANGED'
                  AND e.target_type = 'location'
                  AND e.target_id = CAST(printers.location_id AS text)
                  AND (printers.claimed_at IS NULL OR e.created_at <= printers.claimed_at));

ALTER TABLE printers ADD CONSTRAINT fk_printers_tenant_id_location_id_claim_broker_id
    FOREIGN KEY (tenant_id, location_id, claim_broker_id)
    REFERENCES location_brokers (tenant_id, location_id, id) ON DELETE RESTRICT;
-- Covers that foreign key and everything the shorter index did.
CREATE INDEX ix_printers_tenant_id_location_id_claim_broker_id
    ON printers (tenant_id, location_id, claim_broker_id);
DROP INDEX ix_printers_tenant_id_location_id;

-- One claim per CPU id on the platform's broker. A restaurant's own broker is its own business.
DROP INDEX uq_printers_claimed_cpu_id;
CREATE UNIQUE INDEX uq_printers_claimed_cpu_id ON printers (cpu_id)
    WHERE claimed_at IS NOT NULL AND claim_broker_id IS NULL;
