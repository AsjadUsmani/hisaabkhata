#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
umask 077
if [ -e .env ]; then echo 'Existing .env preserved.'; exit 1; fi
mkdir -p .sandbox
for name in DB_OWNER_PASSWORD DB_APP_PASSWORD HD_SECRET; do
  printf '%s=%s\n' "$name" "$(openssl rand -base64 32)"
done > .env

printf 'HD_UID=%s\nHD_GID=%s\n' "$(id -u)" "$(id -g)" >> .env
