---
layout: default
title: CAS - JDBC Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# JDBC Throttling Authentication Attempts

Queries a database data source used by the CAS audit facility to 
prevent successive failed login attempts for a particular username 
from the same IP address. This component requires and 
depends on the [JDBC auditing functionality](../audits/Audits-Database.html).

The throttle opens its own connection to the database, defined through CAS properties, which must point at the database
that holds the audit trail. Failed attempts are found by the audit action that records an authentication failure and by
the application code of the audit records, both of which can be defined through CAS properties.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-jdbc" %}

{% include_cached casproperties.html properties="cas.authn.throttle.jdbc" %}
