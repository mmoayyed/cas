---
layout: default
title: CAS - JDBC Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# JDBC Throttling Authentication Attempts

Keeps failed login attempts and throttling locks in a relational database, so that every CAS node sees the same
attempts and locks. The records live in a table of their own, which CAS creates and updates according to the schema
settings of its database connection, all defined through CAS properties. The audit trail is not read. Each record is
removed once it can no longer throttle anyone; unlocking a user through the actuator endpoint, the admin dashboard or the
MCP server removes the user's records from the table. When the database is turned off, failed attempts are kept in memory.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-jdbc" %}

{% include_cached casproperties.html properties="cas.authn.throttle.jdbc" %}
