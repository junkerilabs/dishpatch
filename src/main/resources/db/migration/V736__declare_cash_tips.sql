-- KAN-509: people say what cash tips they got when they clock out, for the day's tips by person.

-- What stands for the shift now; empty when nobody asked or said so. A manager's correction keeps
-- the amount before in time_entry_changes, like the times.
ALTER TABLE time_entries
    ADD COLUMN cash_tips numeric(12, 2),
    ADD CONSTRAINT ck_time_entries_cash_tips CHECK (cash_tips >= 0) NOT VALID;

-- What the person said themselves, which never changes.
ALTER TABLE time_punches
    ADD COLUMN cash_tips numeric(12, 2),
    ADD CONSTRAINT ck_time_punches_cash_tips
        CHECK (cash_tips IS NULL OR (cash_tips >= 0 AND kind = 'CLOCK_OUT')) NOT VALID;

-- The owner switches the question off where nobody gets any.
ALTER TABLE time_clock_settings
    ADD COLUMN asks_cash_tips boolean NOT NULL DEFAULT true;
