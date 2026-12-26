---
layout: default
title: CAS - Prometheus Storage - CAS Metrics
category: Monitoring & Statistics
---

{% include variables.html %}

# Prometheus Storage - CAS Metrics

Prometheus expects to scrape or poll individual app instances for metrics. Spring Boot provides an actuator endpoint
available at `/actuator/prometheus` to present a Prometheus scrape with the appropriate format.

The endpoint is available once the following module is included in the WAR Overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-metric-registries" %}

Here is an example `scrape_config` to add to `prometheus.yml`:

```yaml
scrape_configs:
  - job_name: 'spring'
    metrics_path: '/actuator/prometheus'
    static_configs:
      - targets: ['HOST:PORT']
``` 
