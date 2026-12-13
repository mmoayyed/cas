---
layout: default
title: CAS - MongoDb Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# MongoDb Throttling Authentication Attempts

Keeps failed login attempts and throttling locks in a MongoDb collection, so that every CAS node sees the same attempts
and locks. Each record carries the time after which it can no longer throttle anyone, and MongoDb removes it on its own
once that time has passed. The connection and the collection are defined through CAS properties; the audit trail is not
read, and the collection must be one of its own, never the collection of the audit trail. Unlocking a user through the
actuator endpoint, the admin dashboard or the MCP server removes the user's records
from the collection.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-mongo" %}

{% include_cached casproperties.html properties="cas.authn.throttle.mongo" %}
