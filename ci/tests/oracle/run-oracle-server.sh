#!/bin/bash

# while sleep 9m; do echo -e '\n=====[ Gradle build is still running ]====='; done &

export DOCKER_IMAGE="gvenzl/oracle-free:23"
echo "Running Oracle docker container..."
docker stop oracle-db || true && docker rm oracle-db || true
docker run --quiet  --rm -d -p 1521:1521 \
  -e ORACLE_PASSWORD=Oradoc_db1 \
  -e APP_USER=cas \
  -e APP_USER_PASSWORD=cas \
  --name oracle-db --rm ${DOCKER_IMAGE}
echo "Waiting for Oracle docker container to prepare..."
attempt=0
until docker logs oracle-db 2>&1 | grep -q "DATABASE IS READY TO USE"; do
   if [[ $((++attempt)) -ge 150 ]] || ! docker ps --format '{{.Names}}' | grep -qx "oracle-db"; then
      echo "Oracle docker container failed to start."
      docker logs oracle-db 2>&1 | tail -200
      exit 1
   fi
   sleep 2
done
echo "Oracle docker container is running."
