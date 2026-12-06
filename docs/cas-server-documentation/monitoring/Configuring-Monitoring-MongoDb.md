---
layout: default
title: CAS - MongoDb Monitoring
category: Monitoring & Statistics
---

{% include variables.html %}

# MongoDb Monitoring

Monitor the status and availability of a MongoDb database.

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-mongo-monitor" %}

{% include_cached casproperties.html properties="cas.monitor.mongo" %}

{% include_cached actuators.html endpoints="health" healthIndicators="mongoHealthIndicator" %}

## Cluster Topology

The [cluster topology](../high_availability/Cluster-Topology.html) lists the replica set members of the MongoDb
deployments that CAS features such as the ticket or service registry connect to, each member once, with its replica set,
its state and the features that use it; server-side HTTP sessions and the MongoDb configuration source are not
included. This does not require the monitoring module.
