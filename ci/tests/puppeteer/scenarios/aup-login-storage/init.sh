#!/bin/bash
"${PWD}/ci/tests/httpbin/run-httpbin-server.sh" || exit 1
"${PWD}/ci/tests/postgres/run-postgres-server.sh" || exit 1
"${PWD}/ci/tests/mongodb/run-mongodb-server.sh" || exit 1
"${PWD}/ci/tests/redis/run-redis-server.sh" || exit 1
"${PWD}/ci/tests/ldap/run-ldap-server.sh" || exit 1
"${PWD}/ci/tests/ldap/add-ldap-entries.sh" "${PWD}/ci/tests/puppeteer/scenarios/${SCENARIO}/aup.ldif" || exit 1

for attempt in {1..30}; do
  docker exec postgres-server psql -U postgres -c "SELECT 1" >/dev/null 2>&1 && break
  echo "Waiting for Postgres, attempt ${attempt}"
  sleep 2
done
echo "Removing acceptable usage policy decisions kept in Postgres by earlier runs"
docker exec postgres-server psql -U postgres -c "DROP TABLE IF EXISTS acceptable_usage_policy_record;" || exit 1
