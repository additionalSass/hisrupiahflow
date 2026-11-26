#!/bin/sh
set -eu
psql --username "$POSTGRES_USER" --dbname postgres -v ON_ERROR_STOP=1 \
 -v owner_pw="$WALLET_OWNER_PASSWORD" -v wallet_pw="$WALLET_DB_PASSWORD" \
 -v bank_pw="$BANK_DB_PASSWORD" -v kc_pw="$KC_DB_PASSWORD" -f /opt/hrf/init.sql
