#!/bin/sh
# Adds an account for the app, with a password that works for the first sign-in only.
# Usage: ./add-user.sh <username>
set -eu
cd "$(dirname "$0")"

LC_ALL=C
name=${1:-}
case "$name" in
    "" | ? | [!a-z0-9]* | *[!a-z0-9._-]*) name= ;;
esac
if [ $# -ne 1 ] || [ -z "$name" ] || [ ${#name} -gt 30 ]; then
    echo "usage: ./add-user.sh <username>, with small letters, numbers and . _ -" >&2
    exit 2
fi
password=$(od -An -N10 -tx1 /dev/urandom | tr -d ' \n')

# The passwords go in through the input, because other users of a computer can see arguments.
printf '%s\n' "$password" | docker compose exec -T -e NEW_USER="$1" keycloak bash -euc '
    read -r password
    kcadm() { /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/add-user.config; }
    trap "rm -f /tmp/add-user.config" EXIT
    KC_CLI_PASSWORD=$KC_BOOTSTRAP_ADMIN_PASSWORD kcadm config credentials \
        --server http://localhost:8080 --realm master --user "$KC_BOOTSTRAP_ADMIN_USERNAME"
    printf "{\"username\":\"%s\",\"enabled\":true,\"credentials\":[{\"type\":\"password\",\"value\":\"%s\",\"temporary\":true}]}" \
        "$NEW_USER" "$password" | kcadm create users -r sports-news -f -
' >&2

echo "Username: $1"
echo "Password for the first sign-in: $password"
