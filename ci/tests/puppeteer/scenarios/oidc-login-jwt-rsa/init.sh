#!/bin/bash
set -e
if [[ -z $TMPDIR ]]; then
  TMPDIR=${TEMP:-/tmp}
fi
echo "Removing previous keystore at ${TMPDIR}/keystore.jwks"
rm -f "${TMPDIR}/keystore.jwks"

${PWD}/ci/tests/httpbin/run-httpbin-server.sh

# The client httpsjwksclient publishes its keys at https://localhost:9859 (httpbin behind a TLS proxy whose certificate
# is generated when its container starts). CAS fetches client keys with the TLS settings of its HTTP client, so the
# certificates presented on 9859 go into the truststore that the cas.http-client.truststore properties (script.json)
# hand to CAS, which trusts them in addition to the JVM's own. CAS still verifies that the certificate names localhost,
# the host of the key set URL.
HTTPBIN_TRUST_DIR="${PWD}/ci/tests/puppeteer/overlay/oidc-login-jwt-rsa"
HTTPBIN_TRUSTSTORE="${HTTPBIN_TRUST_DIR}/httpbin-truststore.p12"
mkdir -p "${HTTPBIN_TRUST_DIR}"
rm -f "${HTTPBIN_TRUSTSTORE}" "${HTTPBIN_TRUST_DIR}"/httpbin-cert-*.pem
for attempt in $(seq 1 60); do
  openssl s_client -connect localhost:9859 -servername localhost -showcerts </dev/null 2>/dev/null \
    | awk -v dir="${HTTPBIN_TRUST_DIR}" '
        /-----BEGIN CERTIFICATE-----/ { count++; file = sprintf("%s/httpbin-cert-%d.pem", dir, count) }
        file != "" { print > file }
        /-----END CERTIFICATE-----/ { close(file); file = "" }' || true
  if ls "${HTTPBIN_TRUST_DIR}"/httpbin-cert-*.pem >/dev/null 2>&1; then
    break
  fi
  echo "Waiting for httpbin to answer over TLS on port 9859 (attempt ${attempt})..."
  sleep 1
done
if ! ls "${HTTPBIN_TRUST_DIR}"/httpbin-cert-*.pem >/dev/null 2>&1; then
  echo "httpbin did not present a certificate on port 9859"
  exit 1
fi
for certificate in "${HTTPBIN_TRUST_DIR}"/httpbin-cert-*.pem; do
  openssl x509 -in "${certificate}" -noout -subject -ext subjectAltName 2>/dev/null || true
  keytool -importcert -noprompt -alias "$(basename "${certificate}" .pem)" -file "${certificate}" \
    -keystore "${HTTPBIN_TRUSTSTORE}" -storepass changeit -storetype PKCS12 >/dev/null || {
    echo "Unable to add ${certificate} to ${HTTPBIN_TRUSTSTORE}"
    exit 1
  }
done
echo "Created ${HTTPBIN_TRUSTSTORE} with the certificates httpbin presents on port 9859"
