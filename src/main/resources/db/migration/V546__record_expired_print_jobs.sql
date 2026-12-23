-- A print task that waited too long to be worth printing records its copies as EXPIRED instead
-- of printing them late (KAN-286), so staff see on the order that the ticket did not print and
-- can reprint it.
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_outcome;

ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_outcome CHECK (
    outcome IN ('PRINTED', 'RECEIVED_NOT_PRINTED', 'TIMED_OUT', 'DISCARDED', 'NOT_RECEIVED',
                'EXPIRED'));
