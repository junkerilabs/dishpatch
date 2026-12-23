-- Stripe event payload retention (KAN-260) empties the payloads of finished events by when they
-- finished. Only rows still holding a payload are indexed, so once the backlog is emptied each
-- nightly run reads just the newly finished events, not the whole history. The retention query
-- repeats this predicate as a literal so the planner can use the index.
CREATE INDEX ix_integration_events_processed_at
    ON integration_events (processed_at)
    WHERE processed_at IS NOT NULL AND payload <> CAST('{}' AS jsonb);
