#!/bin/bash

if [[ -f "${TMPDIR}/${SCENARIO}-token-server.pid" ]]; then
  echo "Stopping the token endpoint"
  kill "$(cat "${TMPDIR}/${SCENARIO}-token-server.pid")" 2>/dev/null || true
  rm -f "${TMPDIR}/${SCENARIO}-token-server.pid"
fi
cat "${TMPDIR}/${SCENARIO}-token-server.log" 2>/dev/null || true
rm -f "${TMPDIR}/${SCENARIO}-key.pem" "${TMPDIR}/${SCENARIO}-credentials.json"
