-- An order document no printer of the location prints is recorded as NO_PRINTER instead of going
-- to a printer of the other role (KAN-290), so staff see on the order that it did not print. Such
-- a row names no printer.
--
-- The checks only allow more than before, so existing rows already pass them.
ALTER TABLE print_jobs ALTER COLUMN printer_id DROP NOT NULL;
ALTER TABLE print_jobs ALTER COLUMN printer_name DROP NOT NULL;

ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_outcome;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_outcome CHECK (
    outcome IN ('PRINTED', 'RECEIVED_NOT_PRINTED', 'TIMED_OUT', 'DISCARDED', 'NOT_RECEIVED',
                'EXPIRED', 'NO_PRINTER')) NOT VALID;

ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_printer CHECK (
    CASE WHEN outcome = 'NO_PRINTER' THEN printer_id IS NULL AND printer_name IS NULL
         ELSE printer_id IS NOT NULL AND printer_name IS NOT NULL END) NOT VALID;
