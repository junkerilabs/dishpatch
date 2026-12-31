-- A ticket that a cook put first (KAN-451): every screen shows it above the others until it is
-- finished or put back. Tickets that are there now are none of them.
ALTER TABLE kitchen_tickets
    ADD COLUMN priority boolean NOT NULL DEFAULT false;
