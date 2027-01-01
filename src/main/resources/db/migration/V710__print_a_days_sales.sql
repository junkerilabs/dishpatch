-- KAN-496: what a location sold on one day prints on its receipt printers, and belongs to no order.
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_document;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_document CHECK (document IN (
    'KITCHEN_TICKET', 'CUSTOMER_RECEIPT', 'TEST_PAGE', 'DRAWER_REPORT', 'DAY_SALES')) NOT VALID;
ALTER TABLE print_jobs DROP CONSTRAINT ck_print_jobs_order_id;
ALTER TABLE print_jobs ADD CONSTRAINT ck_print_jobs_order_id
    CHECK ((order_id IS NULL) = (document IN ('TEST_PAGE', 'DRAWER_REPORT', 'DAY_SALES')))
    NOT VALID;
