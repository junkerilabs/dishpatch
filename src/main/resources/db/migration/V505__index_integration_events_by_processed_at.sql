-- Stripe event payload retention (KAN-260) finds finished events by when they finished.
CREATE INDEX ix_integration_events_processed_at
    ON integration_events (processed_at)
    WHERE processed_at IS NOT NULL;
