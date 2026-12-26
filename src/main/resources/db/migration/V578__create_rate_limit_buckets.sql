-- Token buckets of rate limits and daily budgets, shared by every instance (KAN-294). Bucket4j owns
-- the columns and their types, so SchemaConventionsIT leaves the table out of the key and
-- audit-column rules, as it does db-scheduler's. The id is a SHA-256 hash: no row names a
-- restaurant, a person or an address. expires_at is in milliseconds since 1970.
CREATE TABLE rate_limit_buckets (
    id         varchar(64) NOT NULL,
    state      bytea,
    expires_at bigint,
    CONSTRAINT pk_rate_limit_buckets PRIMARY KEY (id)
);

-- The hourly cleanup removes the rows of buckets that are full again.
CREATE INDEX ix_rate_limit_buckets_expires_at ON rate_limit_buckets (expires_at);
