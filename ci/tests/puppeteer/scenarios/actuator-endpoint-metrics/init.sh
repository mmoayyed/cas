#!/bin/bash

echo "Running Prometheus docker container..."
export DOCKER_IMAGE="prom/prometheus:v3.17.0"
docker stop prom-server || true && docker rm prom-server || true
docker run --quiet  --rm -d -p 9090:9090 --name "prom-server" \
  -v "${SCENARIO_FOLDER}/prometheus.yml":/etc/prometheus/prometheus.yml \
  ${DOCKER_IMAGE}
sleep 1
docker ps | grep "prom-server"
retVal=$?
if [ $retVal == 0 ]; then
    PROM_SERVER_IP=$(docker inspect prom-server | jq '.[].NetworkSettings.Networks.bridge.IPAddress')
    PROM_SERVER_IP=`sed -e 's/^"//' -e 's/"$//' <<<"$PROM_SERVER_IP"`
    echo "Prometheus docker container is running on ${PROM_SERVER_IP}"
else
    echo "Prometheus docker container failed to start."
    exit $retVal
fi

echo "Running Grafana docker container..."
export DOCKER_IMAGE="grafana/grafana-oss:13.0.2"
docker stop grafana-server || true && docker rm grafana-server || true
docker run --quiet  --rm -d -p 3000:3000 --name "grafana-server" \
  -e GF_SECURITY_ADMIN_PASSWORD=admin \
  -e GF_SERVER_DOMAIN=localhost \
  -e GF_INSTALL_PLUGINS=grafana-clock-panel,grafana-simple-json-datasource \
  -e "GF_LOG_MODE=console file" \
  ${DOCKER_IMAGE}
echo "Waiting for Grafana to answer..."
attempt=0
until curl --silent --fail --output /dev/null http://localhost:3000/api/health; do
    if [[ $((++attempt)) -ge 90 ]] || ! docker ps --format '{{.Names}}' | grep -qx "grafana-server"; then
        echo "Grafana did not start"
        docker logs grafana-server
        exit 1
    fi
    sleep 2
done
echo "Grafana docker container is running"

echo "Setting up Grafana data source"
generate_post_data()
{
  cat <<EOF
{
  "id": 1,
  "uid": "7VAxQRY4z",
  "orgId": 1,
  "name": "Prometheus",
  "type": "prometheus",
  "typeName": "Prometheus",
  "typeLogoUrl": "public/app/plugins/datasource/prometheus/img/prometheus_logo.svg",
  "access": "proxy",
  "url": "http://$PROM_SERVER_IP:9090",
  "basicAuth": false,
  "isDefault": true,
  "jsonData": {
    "httpMethod": "POST",
    "timeout": 5
  },
  "readOnly": false
}
EOF
}

generate_post_data
curl -v --fail -X POST http://admin:admin@localhost:3000/api/datasources \
  -H 'Content-Type: application/json' \
  -d "$(generate_post_data)"
retVal=$?
if [ $retVal != 0 ]; then
    echo "Grafana data source setup failed"
    exit $retVal
fi
