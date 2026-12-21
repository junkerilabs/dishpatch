-- The application's database connections right now: busy, and open in all. run.sh samples this
-- during a load test. psql variable: app_login.
SELECT count(*) FILTER (WHERE state <> 'idle') || ',' || count(*)
FROM pg_stat_activity
WHERE usename = :'app_login';
