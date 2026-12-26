---
layout: default
title: CAS - JDBC Acceptable Usage Policy
category: Acceptable Usage Policy
---

{% include variables.html %}

# JDBC Acceptable Usage Policy

CAS can be configured to use a relational database as the storage mechanism. Acceptance decisions are kept
in a table of their own that CAS manages: each record notes the user and when the policy was accepted, and
forgetting a decision removes its record. The table is created and updated according to the schema generation
behavior of the database connection, so an in-memory database works without any setup. The user is identified
by the principal id by default, or optionally by the value of a principal attribute, as can be defined through
CAS properties.

Support is enabled by including the following dependency in the WAR overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-aup-jdbc" %}

{% include_cached casproperties.html properties="cas.acceptable-usage-policy.jdbc" %}
