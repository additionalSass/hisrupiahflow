#!/bin/sh
set -eu
origin=$(sed -n 's/^PUBLIC_ORIGIN=//p' .env)
attempt=0
until curl --noproxy '*' -fsS --cacert .runtime/authority/ca.crt "$origin/actuator/health" >/dev/null 2>&1 &&
      curl --noproxy '*' -fsS --cacert .runtime/authority/ca.crt "$origin/id/realms/hisrupiah/.well-known/openid-configuration" >/dev/null 2>&1; do
  attempt=$((attempt+1))
  if [ "$attempt" -ge 120 ]; then echo "Readiness timeout. Inspect wallet and identity service logs." >&2; exit 1; fi
  sleep 2
done
echo "Wallet and identity provider are ready."
