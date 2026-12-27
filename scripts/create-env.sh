#!/usr/bin/env bash
# Creates the file .env from .env.example, with a random password wherever one is missing. An existing file is never
# changed, because the database keeps the password it was created with.
set -euo pipefail
cd "$(dirname "$0")/.."

if [ -e .env ]; then
  echo ".env exists already and stays as it is"
  exit 0
fi

# Readable by its owner only.
umask 077
while IFS= read -r line; do
  case "$line" in
    *_PASSWORD=) echo "$line$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')" ;;
    *) echo "$line" ;;
  esac
done <.env.example >.env.part
mv .env.part .env
echo "Created .env with random passwords"
