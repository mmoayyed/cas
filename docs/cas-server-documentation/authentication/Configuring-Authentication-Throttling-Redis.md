---
layout: default
title: CAS - Redis Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# Redis Throttling Authentication Attempts

Keeps failed login attempts and throttling locks in Redis, so that every CAS node sees the same attempts and locks. Each
record is kept under a key built from the client IP address and the username (compared the way [failure
throttling](Configuring-Authentication-Throttling-Failure.html) compares usernames), which expires on its own once the
record can no longer throttle anyone. The Redis connection is defined through CAS properties of its own; the audit trail
is not read. Unlocking a user through the actuator endpoint, the admin dashboard or the MCP server removes the user's
records. When Redis is turned off, failed attempts are kept in memory.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-redis" %}

{% include_cached casproperties.html properties="cas.authn.throttle.redis" %}
