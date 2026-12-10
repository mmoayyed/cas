#!/bin/bash
echo -e "Removing previous SAML metadata directories from ${SCENARIO_FOLDER}"
rm -Rf "${SCENARIO_FOLDER}/saml-md"
rm -Rf "${SCENARIO_FOLDER}/sp-md"
