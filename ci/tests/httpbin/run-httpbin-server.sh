#!/bin/bash

RED="\e[31m"
GREEN="\e[32m"
ENDCOLOR="\e[0m"

function printgreen() {
  printf "🍀 ${GREEN}$1${ENDCOLOR}\n"
}

function printred() {
  printf "🚨  ${RED}$1${ENDCOLOR}\n"
}

printgreen "Running httpbin docker container..."
COMPOSE_FILE="${PWD}/ci/tests/httpbin/docker-compose.yml"
test -f $COMPOSE_FILE || COMPOSE_FILE=docker-compose.yml
docker compose -f $COMPOSE_FILE down >/dev/null 2>/dev/null || true
docker compose -f $COMPOSE_FILE up -d --quiet-pull

function waitForHttpbin() {
  local url
  local attempt
  for url in "http://localhost:9889/get" "https://localhost:9859/get"; do
    attempt=0
    until curl --silent --insecure --fail --output /dev/null --max-time 5 "${url}"; do
      if [[ $((++attempt)) -ge 60 ]]; then
        printred "httpbin did not answer at ${url}"
        docker compose -f "${COMPOSE_FILE}" logs httpbin-http httpbin-https
        return 1
      fi
      sleep 1
    done
  done
  printgreen "httpbin is answering on ports 9889 and 9859"
}
waitForHttpbin || exit 1
export REQUEST_BASKET_AUTHZ_TOKEN="SV00cPIKRdWjGkN1vkbEbPdhtvV5vIJ0ajygcdnZVBgl";
echo -e "\n"
# docker compose -f $COMPOSE_FILE logs &
