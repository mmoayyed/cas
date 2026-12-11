#!/bin/bash
echo "Copying the tenant definitions to ${TMPDIR}/${SCENARIO}-tenants.json, which Palantir's tenant import writes to"
cp -f "${PWD}/ci/tests/puppeteer/scenarios/${SCENARIO}/tenants.json" "${TMPDIR}/${SCENARIO}-tenants.json"
