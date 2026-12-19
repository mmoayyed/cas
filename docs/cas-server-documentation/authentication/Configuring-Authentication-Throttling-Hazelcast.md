---
layout: default
title: CAS - Hazelcast Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# Hazelcast Throttling Authentication Attempts

This feature uses a distributed Hazelcast map to record throttled authentication attempts, so that every CAS node
sees the same failed attempts. Each record expires from the map on its own once it can no longer throttle anyone, so
the scheduled cleanup leaves the map alone. The map lives in the Hazelcast cluster of the
[Hazelcast ticket registry](../ticketing/Hazelcast-Ticket-Registry.html), which must be present; of the settings below,
only those that shape the map itself, such as eviction, backups and the merge policy, apply. The name of the map can be
defined through CAS properties, so that CAS deployments sharing one cluster do not throttle one another's users.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-hazelcast" %}

{% include_cached casproperties.html properties="cas.authn.throttle.hazelcast.map-name" %}

{% include_cached {{ version }}/hazelcast-configuration.md configKey="cas.authn.throttle.hazelcast" %}
