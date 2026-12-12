#!/bin/bash

RED="\e[31m"
GREEN="\e[32m"
ENDCOLOR="\e[0m"

function printred() {
  printf "\n🔥 ${RED}$1${ENDCOLOR}\n"
}

function printgreen() {
  printf "\n🍀 ${GREEN}$1${ENDCOLOR}\n"
}

# while sleep 9m; do echo -e '\n=====[ Gradle build is still running ]====='; done &

# Using variables to turn off msys2 bash on windows behavior of messing with anything resembling a path
export DOCKER_IMAGE="mcr.microsoft.com/mssql/server:2022-CU28-GDR1-ubuntu-22.04"
#export MSYS2_ARG_CONV_EXCL="*"
#export MSYS_NO_PATHCONV=1

printgreen "Running SQL Server docker container..."
docker stop mssql-server || true

docker run --quiet  --platform linux/amd64 -d -e "ACCEPT_EULA=Y" -e "MSSQL_SA_PASSWORD=p@ssw0rd" \
    -p 1433:1433 --rm --name "mssql-server" ${DOCKER_IMAGE}
docker logs -f mssql-server &> mssql.log &
printgreen "Waiting for SQL Server to accept connections..."
ready=false
for attempt in $(seq 1 90); do
    if docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'SELECT 1' &>/dev/null; then
        ready=true
        break
    fi
    if ! docker ps --format '{{.Names}}' | grep -qx "mssql-server"; then
        break
    fi
    sleep 2
done
if [[ "${ready}" == "true" ]]; then
    printgreen "SQL Server docker container is running."

    printgreen "Creating audit database"
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE audit;'

    printgreen "Creating saml database"
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE saml;'

    printgreen "Creating samlidp database"  
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE samlidp;'

    printgreen "Creating services database"
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE services;'

    printgreen "Creating yubikey database"
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE yubikey;'

    printgreen "Creating tickets database"
    docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' -Q 'CREATE DATABASE tickets;'

    # SQL Server reads under READ COMMITTED take shared locks, where Postgres and InnoDB use row
    # versioning. Tests that run concurrently against one table therefore deadlock on this vendor and
    # on no other. Row versioning is turned on here rather than worked around in the tests. It needs
    # exclusive access to the database, so it runs before anything connects.
    for database in audit saml samlidp services yubikey tickets; do
        printgreen "Enabling read-committed snapshot isolation for ${database}"
        docker exec mssql-server /opt/mssql-tools18/bin/sqlcmd -C -S localhost -U SA -P 'p@ssw0rd' \
            -Q "ALTER DATABASE ${database} SET READ_COMMITTED_SNAPSHOT ON WITH ROLLBACK IMMEDIATE;"
    done

    rm -Rf ./mssql.log
else
    printred "SQL Server did not accept connections."
    cat mssql.log
    exit 1
fi

