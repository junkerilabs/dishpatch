-- Geography types and functions for delivery zones and location points (blueprint decision D3).
-- Checked first so databases that already ship the extension migrate without a notice.
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'postgis') THEN
        CREATE EXTENSION postgis;
    END IF;
END
$$;
