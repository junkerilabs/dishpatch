-- An order document no printer of the location prints is recorded without a printer, as not
-- received, instead of going to a printer of the other role (KAN-290), so staff see on the order
-- that it did not print.
ALTER TABLE print_jobs ALTER COLUMN printer_id DROP NOT NULL;
ALTER TABLE print_jobs ALTER COLUMN printer_name DROP NOT NULL;

-- Every existing row names its printer, so nothing has to be checked now.
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_printer CHECK (
    (printer_id IS NULL) = (printer_name IS NULL)
    AND (printer_id IS NOT NULL OR outcome IS NOT DISTINCT FROM 'NOT_RECEIVED')) NOT VALID;
