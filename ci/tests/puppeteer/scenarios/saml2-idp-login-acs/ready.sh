#!/bin/bash
metadataDirectory="${PWD}/ci/tests/puppeteer/scenarios/${SCENARIO}/saml-md"
spMetadataDirectory="${PWD}/ci/tests/puppeteer/scenarios/${SCENARIO}/sp-md"

echo "Accessing CAS SAML2 identity provider metadata"
curl -k -I https://localhost:8443/cas/idp/metadata

cert=$(cat "${metadataDirectory}"/idp-signing.crt | sed 's/-----BEGIN CERTIFICATE-----//g' | sed 's/-----END CERTIFICATE-----//g')
export IDP_SIGNING_CERTIFICATE=$cert
cert=$(cat "${metadataDirectory}"/idp-encryption.crt | sed 's/-----BEGIN CERTIFICATE-----//g' | sed 's/-----END CERTIFICATE-----//g')
export IDP_ENCRYPTION_CERTIFICATE=$cert

chmod +x "${PWD}/ci/tests/saml2/run-saml-server.sh"
"${PWD}/ci/tests/saml2/run-saml-server.sh" || exit 1

# CAS gets a copy of each service provider's metadata whose assertion consumer services point elsewhere, so the
# assertion consumer service that SimpleSAMLphp puts in its authentication requests is not in the metadata CAS holds.
mkdir -p "${spMetadataDirectory}"
for sp in signed-sp default-sp; do
  metadataUrl="http://localhost:9443/simplesaml/module.php/saml/sp/metadata.php/${sp}"
  xml="$(curl -fsS --retry 10 --retry-delay 3 --retry-all-errors "${metadataUrl}")" || exit 1
  echo "${xml}" | perl -0pe 's#(AssertionConsumerService\b[^>]*?\bLocation=")[^"]*"#${1}https://localhost:9859/anything/registered-acs"#gs' \
    > "${spMetadataDirectory}/${sp}.xml"
  if grep -q "saml2-acs.php/${sp}" "${spMetadataDirectory}/${sp}.xml" \
    || ! grep -q "anything/registered-acs" "${spMetadataDirectory}/${sp}.xml"; then
    echo "Could not move the assertion consumer services of ${sp} out of its metadata"
    cat "${spMetadataDirectory}/${sp}.xml"
    exit 1
  fi
  echo "Stored metadata of ${sp} without its own assertion consumer services"
done
