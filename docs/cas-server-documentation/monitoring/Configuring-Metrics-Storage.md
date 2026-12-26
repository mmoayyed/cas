---
layout: default
title: CAS - Storage - CAS Metrics
category: Monitoring & Statistics
---

{% include variables.html %}

# Storage - CAS Metrics

CAS metrics may be routed to varying types of databases for storage and analytics. The following options are available:

- Simple (Memory)
- Graphite
- Ganglia
- Atlas
- Statsd
- InfluxDb
- Prometheus
- New Relic
- AWS CloudWatch
- ...
  
Metrics are largely handled by [Micrometer](https://micrometer.io/). Choose the appropriate storage 
technology that best fits your needs and requirements.

Exporting metrics to these systems, including the Prometheus actuator endpoint, is enabled by including the
following module in the WAR Overlay; AWS CloudWatch has [its own module](Configuring-Metrics-Storage-Cloudwatch.html):

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-metric-registries" %}
