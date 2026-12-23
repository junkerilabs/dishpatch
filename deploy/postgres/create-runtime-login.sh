#!/bin/sh
# Creates the login the application connects with (KAN-209), or resets its password when it
# already exists. The PostgreSQL image runs this once, when the database volume is first created;
# run it by hand to add the login to an existing database or to change its password:
#   docker compose exec postgres sh /docker-entrypoint-initdb.d/10-create-runtime-login.sh
# On a managed cluster (production), the database-setup service runs it with the cluster's address:
#   docker compose run --rm database-setup
#
# POSTGRES_USER owns the schema and runs the migrations. APP_DB_USERNAME gets no rights here: the
# Flyway migration V24 grants it read and write access to the tables and nothing more.
set -eu

: "${APP_DB_USERNAME:?Set the runtime login name}"
: "${APP_DB_PASSWORD:?Set the runtime login password}"

# Resetting the schema owner's password here would lock the migrations out, so the two logins
# must differ.
if [ "$APP_DB_USERNAME" = "$POSTGRES_USER" ]; then
  echo "APP_DB_USERNAME must differ from POSTGRES_USER, which owns the schema" >&2
  exit 1
fi

# The values go in as psql variables and are quoted by format(), never pasted into the SQL text.
psql -v ON_ERROR_STOP=1 --no-psqlrc --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v login="$APP_DB_USERNAME" -v password="$APP_DB_PASSWORD" <<'SQL'
SELECT format(
         CASE WHEN EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'login')
              THEN 'ALTER ROLE %I WITH LOGIN PASSWORD %L'
              ELSE 'CREATE ROLE %I WITH LOGIN PASSWORD %L'
         END,
         :'login', :'password')
\gexec
SQL
