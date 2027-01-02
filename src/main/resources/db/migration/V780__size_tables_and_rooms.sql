-- How large an owner draws a table and its room, in percent of the usual size. Everything that is
-- there now keeps the size it has. Like its name, a room's size is on each of its tables.
ALTER TABLE dining_tables
    ADD COLUMN plan_width integer NOT NULL DEFAULT 100,
    ADD COLUMN plan_height integer NOT NULL DEFAULT 100,
    ADD COLUMN room_width integer NOT NULL DEFAULT 100,
    ADD COLUMN room_height integer NOT NULL DEFAULT 100,
    ADD CONSTRAINT ck_dining_tables_plan_size CHECK (
        plan_width BETWEEN 50 AND 300 AND plan_height BETWEEN 50 AND 300),
    ADD CONSTRAINT ck_dining_tables_room_size CHECK (
        room_width BETWEEN 50 AND 300 AND room_height BETWEEN 50 AND 300);
