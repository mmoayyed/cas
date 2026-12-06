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

The [cluster topology](../high_availability/Cluster-Topology.html) lists the replica set members of every MongoDb
deployment that CAS connects to for any MongoDb feature, such as the ticket or service registry, each member once, with
its replica set, its state and the features that use it. This does not require the monitoring module.
