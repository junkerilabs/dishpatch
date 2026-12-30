-- KAN-379: the daily sales summaries, split by where the orders were placed.

-- Orders were only placed on the website before there were tills and apps, so that is what every
-- past day is. The release that still runs adds days up without naming a channel; its rows are the
-- website's too, and the nightly run adds up the last week again.
ALTER TABLE sales_day_hours ADD COLUMN channel text NOT NULL DEFAULT 'WEBSITE';
ALTER TABLE sales_day_hours ADD CONSTRAINT ck_sales_day_hours_channel
    CHECK (channel IN ('WEBSITE', 'TILL', 'APP'));

ALTER TABLE sales_day_hours DROP CONSTRAINT uq_sales_day_hours_cell;
ALTER TABLE sales_day_hours ADD CONSTRAINT uq_sales_day_hours_cell UNIQUE
    (tenant_id, location_id, day, hour_of_day, fulfillment, payment_method, currency, channel);

-- The few days that have other orders are added up again tonight, and read from the orders until
-- then.
UPDATE sales_days SET stale = true
 WHERE EXISTS (SELECT 1
                 FROM orders o
                WHERE o.tenant_id = sales_days.tenant_id
                  AND o.location_id = sales_days.location_id
                  AND o.channel <> 'WEBSITE'
                  AND CAST(o.placed_at AT TIME ZONE sales_days.time_zone AS DATE) = sales_days.day);
