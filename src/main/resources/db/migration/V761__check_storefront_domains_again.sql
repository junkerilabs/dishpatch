-- A storefront domain's verification record is looked up again on a schedule, so a domain whose owner
-- lost it stops being the restaurant's. Domains that were added by hand never had a record, so
-- theirs was never seen: they are reported and go on working until the record is published.
ALTER TABLE tenant_domains
    ADD COLUMN record_seen_at       timestamptz,
    ADD COLUMN record_missing_since timestamptz;
