-- Stripe event payload retention (KAN-260) finds finished events by when they finished. A plain
-- index, so the query needs no matching predicate; unfinished events have no processed_at.
CREATE INDEX ix_integration_events_processed_at
    ON integration_events (processed_at);
