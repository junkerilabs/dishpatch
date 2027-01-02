-- KAN-508: a till before 0.6.0 can't ask why a dish comes off that the kitchen already has, so there
-- it comes off without a reason. A till that asked once always can, and from then on has to. No row
-- changes: the column starts empty.
ALTER TABLE devices ADD COLUMN asks_why_since timestamptz;
