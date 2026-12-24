#!/bin/sh
# Makes the file .env with a new random value for each empty secret in .env.example.
# Usage: ./new-env.sh [another file]
set -eu
cd "$(dirname "$0")"
file=${1:-.env}

if [ -e "$file" ]; then
    echo "$file already exists, and the databases know its passwords. Nothing was changed." >&2
    exit 1
fi

random() { # the number of bytes
    od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'
}

umask 077
while IFS= read -r line; do
    case "$line" in
        STORAGE_*_KEY=) echo "${line}GK$(random 12)" ;; # Garage wants this form.
        [A-Z]*=) echo "$line$(random 32)" ;;
        *) echo "$line" ;;
    esac
done < .env.example > "$file.new"
mv "$file.new" "$file"
echo "Made $file. Keep it private."
