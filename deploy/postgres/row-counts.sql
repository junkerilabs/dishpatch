-- Exact row counts of every table in the public schema, one line per table, sorted by name. The
-- restore drill (docs/operations/backup-and-restore.md) runs it against the original and the
-- restored database and compares the two outputs. Reads every table, so run it on a quiet
-- database or a restored copy, not under peak traffic.
SELECT t.table_name,
       (xpath('/row/n/text()',
              query_to_xml(format('SELECT count(*) AS n FROM public.%I', t.table_name),
                           false, true, '')))[1]::text::bigint AS row_count
FROM information_schema.tables t
WHERE t.table_schema = 'public'
  AND t.table_type = 'BASE TABLE'
ORDER BY t.table_name;
