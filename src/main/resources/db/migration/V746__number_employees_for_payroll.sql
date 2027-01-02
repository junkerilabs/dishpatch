-- KAN-512: the number that a restaurant's payroll or accountant knows a person by, for the time
-- sheet's file. Most people have none, and two never share one, also when one of them has left.
ALTER TABLE users
    ADD COLUMN employee_number text,
    ADD CONSTRAINT ck_users_employee_number
        CHECK (length(btrim(employee_number)) BETWEEN 1 AND 32) NOT VALID;

CREATE UNIQUE INDEX uq_users_tenant_id_employee_number ON users (tenant_id, employee_number)
    WHERE employee_number IS NOT NULL;
