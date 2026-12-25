#!/bin/sh
# Makes the file .env with a new random value for each empty secret in .env.example.
# Usage: ./new-env.sh [--public <app name> <sign-in name>] [another file]
#   --public   for the internet: the two domain names that lead to this server
set -eu
cd "$(dirname "$0")"
LC_ALL=C

usage() {
    echo "usage: ./new-env.sh [--public <app name> <sign-in name>] [another file]" >&2
    echo "The two names must be different, such as news.example.com and login.example.com" >&2
    exit 2
}

is_domain() {
    case "$1" in
        *[!a-z0-9.-]* | .* | *. | *..* | -* | *- | *.-* | *-.* | *.[0-9]*[0-9] | *.[0-9]) return 1 ;;
        *.*) [ ${#1} -le 253 ] && [ -z "$(echo "$1" | tr . '\n' | grep -E '.{64}')" ] ;;
        *) return 1 ;;
    esac
}

public=
if [ "${1:-}" = --public ]; then
    [ $# -ge 3 ] && is_domain "$2" && is_domain "$3" && [ "$2" != "$3" ] || usage
    public=yes app=$2 sign_in=$3
    shift 3
fi
[ $# -le 1 ] || usage
file=${1:-.env}
case "$file" in -*) usage ;; esac

if [ -e "$file" ]; then
    echo "$file already exists, and the databases know its passwords. Nothing was changed." >&2
    exit 1
fi

random() { # the number of bytes
    od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'
}

umask 077
{
    while IFS= read -r line; do
        case "$line" in
            STORAGE_*_KEY=) echo "${line}GK$(random 12)" ;; # Garage wants this form.
            [A-Z]*=) echo "$line$(random 32)" ;;
            *) echo "$line" ;;
        esac
    done < .env.example
    if [ "$public" ]; then
        echo
        echo "# For the internet, see compose.public.yaml. Keycloak saves the names at the first start."
        echo "COMPOSE_FILE=compose.yaml:compose.public.yaml"
        echo "APP_HOST=$app"
        echo "SIGN_IN_HOST=$sign_in"
    fi
} > "$file.new"
mv "$file.new" "$file"
echo "Made $file. Keep it private."
