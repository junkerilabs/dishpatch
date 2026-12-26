-- V574 put the foreign keys to orders back without checking the rows already there, to keep its
-- locks short. This checks them. It blocks neither reads nor writes.
DO
$$
DECLARE
    unchecked record;
BEGIN
    FOR unchecked IN
        SELECT conrelid::regclass AS owner, conname AS name
          FROM pg_constraint
         WHERE contype = 'f' AND confrelid = 'orders'::regclass AND NOT convalidated
           AND conparentid = 0
    LOOP
        EXECUTE format('ALTER TABLE %s VALIDATE CONSTRAINT %I', unchecked.owner, unchecked.name);
    END LOOP;
END
$$;
