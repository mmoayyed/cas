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

The [cluster topology](../high_availability/Cluster-Topology.html) lists the servers of the MongoDb deployments
that CAS features such as the ticket or service registry connect to (replica set members, standalone servers and sharded
deployment routers), each server once, with its state and the features that use it; server-side HTTP sessions and the MongoDb configuration source are not
included. This does not require the monitoring module.
