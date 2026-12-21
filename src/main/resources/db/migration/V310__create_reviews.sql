-- Reviews (KAN-148): reviews of a location that managers enter by hand. Syncing reviews from
-- Google waits until after go-live (Dec 18 re-plan); it will add a provider review id column.

CREATE TABLE reviews (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    location_id   uuid        NOT NULL,
    reviewer_name text        NOT NULL,
    rating        smallint    NOT NULL,
    body          text        NOT NULL,
    -- When the customer wrote the review, which may be long before it was entered here.
    reviewed_at   timestamptz NOT NULL,
    source        text        NOT NULL,
    -- Hidden reviews stay for managers but are left out of the public list.
    hidden        boolean     NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_reviews PRIMARY KEY (id),
    CONSTRAINT fk_reviews_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_reviews_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_reviews_reviewer_name CHECK (length(btrim(reviewer_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_reviews_rating CHECK (rating BETWEEN 1 AND 5),
    CONSTRAINT ck_reviews_body CHECK (length(btrim(body)) BETWEEN 1 AND 5000),
    CONSTRAINT ck_reviews_source CHECK (source IN ('GOOGLE', 'YELP', 'OTHER')),
    CONSTRAINT ck_reviews_version CHECK (version >= 0)
);
-- The public list reads a location's visible reviews, newest first.
CREATE INDEX ix_reviews_tenant_id_location_id_reviewed_at
    ON reviews (tenant_id, location_id, reviewed_at DESC);
CREATE TRIGGER trg_reviews_set_updated_at
    BEFORE UPDATE ON reviews
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
