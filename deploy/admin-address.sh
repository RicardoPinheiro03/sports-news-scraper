#!/bin/sh
# Only for the public mode: lets the admin pages of Keycloak sign in at their address on this
# computer. Without it, they use the public sign-in name, and there the realm "master" is closed.
# Run it one time, after the first start. A second run changes nothing.
set -eu
cd "$(dirname "$0")"

docker compose exec -T keycloak bash -euc '
    if [ -z "${KC_HOSTNAME_ADMIN:-}" ]; then
        echo "This is only for the public mode, see README.md." >&2
        exit 1
    fi
    kcadm() { /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/admin-address.config; }
    trap "rm -f /tmp/admin-address.config" EXIT
    KC_CLI_PASSWORD=$KC_BOOTSTRAP_ADMIN_PASSWORD kcadm config credentials \
        --server http://localhost:8080 --realm master --user "$KC_BOOTSTRAP_ADMIN_USERNAME"
    kcadm update realms/master -s "attributes.frontendUrl=$KC_HOSTNAME_ADMIN"
    echo "The admin pages are at $KC_HOSTNAME_ADMIN/admin/"
'
