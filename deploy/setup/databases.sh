#!/bin/sh
# Makes one database for the news and one for Keycloak. Neither user can open the other one.
# PostgreSQL runs this file once, at its first start.
set -eu

psql --set=ON_ERROR_STOP=1 --username=postgres \
    --set=middleware_password="$MIDDLEWARE_DB_PASSWORD" \
    --set=keycloak_password="$KEYCLOAK_DB_PASSWORD" <<'SQL'
CREATE ROLE middleware LOGIN PASSWORD :'middleware_password';
CREATE DATABASE news OWNER middleware;
REVOKE CONNECT ON DATABASE news FROM PUBLIC;

CREATE ROLE keycloak LOGIN PASSWORD :'keycloak_password';
CREATE DATABASE keycloak OWNER keycloak;
REVOKE CONNECT ON DATABASE keycloak FROM PUBLIC;
SQL
