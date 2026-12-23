-- Print job retries (KAN-271). A print task records each copy before sending it, keyed by the task,
-- the printer, the document and the copy number, and sends it with the job's id as the printer's
-- ticket id. A retried task skips the copies that already finished; a copy left unfinished by a
-- crash is sent again with the same ticket id, which the printer recognises and does not print
-- twice. An unfinished copy has no outcome yet and is left out of the print history.
ALTER TABLE print_jobs
    ADD COLUMN task_id     text,
    ADD COLUMN copy_number integer;
ALTER TABLE print_jobs ALTER COLUMN outcome DROP NOT NULL;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_task
    CHECK ((task_id IS NULL) = (copy_number IS NULL) AND copy_number >= 1);
-- Rows from before this change have no task and stay as they are.
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_finished
    CHECK (outcome IS NOT NULL OR task_id IS NOT NULL);
CREATE UNIQUE INDEX uq_print_jobs_task_copy
    ON print_jobs (tenant_id, task_id, printer_id, document, copy_number);
