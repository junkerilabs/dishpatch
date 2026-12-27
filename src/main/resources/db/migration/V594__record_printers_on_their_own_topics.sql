-- A printer that has reported on its own reply or heartbeat topic (KAN-293). From then on its
-- status counts only from its own topics, where the broker lets no other printer write, so a
-- printer on the shared topics can no longer report in its name. A row added again starts over.
ALTER TABLE printers ADD COLUMN reports_on_own_topics boolean NOT NULL DEFAULT false;
