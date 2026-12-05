#!/bin/bash
# Starts the GCP emulators (Cloud Storage on 8100, Pub/Sub on 8085), httpbin and token-server.js (5620). The GCP script runs
# in a shell of its own, since it defines helper functions of its own that would replace those of run.sh if it were sourced.
# The Cloud Storage client needs credentials and asks for an access token before every call: CAS gets a throwaway service
# account key whose token_uri points at token-server.js.
"${PWD}/ci/tests/gcp/run-gcp-server.sh" || return 1
"${PWD}/ci/tests/httpbin/run-httpbin-server.sh" || return 1

SCENARIO_DIRECTORY="${PWD}/ci/tests/puppeteer/scenarios/${SCENARIO}"
PRIVATE_KEY="${TMPDIR}/${SCENARIO}-key.pem"
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "${PRIVATE_KEY}" 2>/dev/null || return 1
jq -n --rawfile key "${PRIVATE_KEY}" '{
  "type": "service_account",
  "project_id": "apereo-cas-gcp",
  "private_key_id": "cas-scenario",
  "private_key": $key,
  "client_email": "cas-scenario@apereo-cas-gcp.iam.gserviceaccount.com",
  "client_id": "1000",
  "token_uri": "http://localhost:5620/token"
}' > "${TMPDIR}/${SCENARIO}-credentials.json" || return 1

if [[ -f "${TMPDIR}/${SCENARIO}-token-server.pid" ]]; then
  kill "$(cat "${TMPDIR}/${SCENARIO}-token-server.pid")" 2>/dev/null || true
fi
echo "Starting the token endpoint"
nohup node "${SCENARIO_DIRECTORY}/token-server.js" > "${TMPDIR}/${SCENARIO}-token-server.log" 2>&1 &
echo $! > "${TMPDIR}/${SCENARIO}-token-server.pid"
for _ in $(seq 1 30); do
  if curl -fsS -o /dev/null http://localhost:5620/health; then
    echo "Token endpoint is ready"
    break
  fi
  sleep 1
done
curl -fsS -o /dev/null http://localhost:5620/health || return 1

echo "Waiting for the Cloud Storage emulator to answer on port 8100..."
for _ in $(seq 1 60); do
  if curl -fsS -o /dev/null "http://localhost:8100/storage/v1/b?project=apereo-cas-gcp"; then
    echo "Cloud Storage emulator is ready"
    return 0
  fi
  sleep 2
done
echo "Cloud Storage emulator did not answer on port 8100"
return 1
