-- What kind of announcement it is, and where, how often and on which days guests see it (KAN-313).
-- The defaults make every announcement written before this change the bar it has always been.
-- days_of_week holds ISO day numbers in the location's time zone, as loyalty_campaigns does; an empty
-- list is every day.
ALTER TABLE location_announcements
    ADD COLUMN type         text       NOT NULL DEFAULT 'BAR',
    ADD COLUMN placement    text       NOT NULL DEFAULT 'EVERY_PAGE',
    ADD COLUMN frequency    text       NOT NULL DEFAULT 'ALWAYS',
    ADD COLUMN days_of_week smallint[] NOT NULL DEFAULT '{}',
    ADD COLUMN promo_code   text,
    ADD COLUMN button_label text,
    ADD COLUMN button_path  text,
    ADD CONSTRAINT ck_location_announcements_type CHECK (type IN ('OFFER', 'ALERT', 'BAR')),
    ADD CONSTRAINT ck_location_announcements_placement
        CHECK (placement IN ('EVERY_PAGE', 'HOME_PAGE', 'MENU_PAGE')),
    ADD CONSTRAINT ck_location_announcements_frequency
        CHECK (frequency IN ('ALWAYS', 'ONCE_PER_VISIT', 'ONCE_PER_DAY', 'ONCE')),
    ADD CONSTRAINT ck_location_announcements_days_of_week
        CHECK (days_of_week <@ ARRAY[1, 2, 3, 4, 5, 6, 7]::smallint[]),
    ADD CONSTRAINT ck_location_announcements_promo_code
        CHECK (promo_code IS NULL OR (type = 'OFFER' AND length(promo_code) BETWEEN 1 AND 50)),
    ADD CONSTRAINT ck_location_announcements_button
        CHECK ((button_label IS NULL) = (button_path IS NULL)),
    ADD CONSTRAINT ck_location_announcements_button_label
        CHECK (length(button_label) BETWEEN 1 AND 40),
    ADD CONSTRAINT ck_location_announcements_button_path
        CHECK (length(button_path) <= 500 AND button_path LIKE '/%' AND button_path NOT LIKE '//%'
            AND position('\' IN button_path) = 0 AND position(' ' IN button_path) = 0);
