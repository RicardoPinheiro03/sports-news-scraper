#!/bin/sh
# Makes the read-only user of the backend, with the rules in contracts/storage/reader.sql.
set -eu

# The middleware makes the tables shortly after its start.
tries=0
until [ "$(psql -qAt -c "SELECT to_regclass('website_status') IS NOT NULL")" = t ]; do
    tries=$((tries + 1))
    if [ "$tries" -ge 60 ]; then
        echo "the middleware did not make the tables" >&2
        exit 1
    fi
    sleep 1
done

psql --quiet --set=ON_ERROR_STOP=1 --file=/reader.sql
psql --quiet --set=ON_ERROR_STOP=1 --set=password="$READER_DB_PASSWORD" <<'SQL'
ALTER ROLE news_reader PASSWORD :'password';
GRANT CONNECT ON DATABASE news TO news_reader;
SQL
echo "the user news_reader is ready"
