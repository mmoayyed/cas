---
layout: default
title: CAS - MongoDb Throttling Authentication Attempts
category: Authentication
---
{% include variables.html %}

# MongoDb Throttling Authentication Attempts

Queries a MongoDb data source used by the CAS audit facility to 
prevent successive failed login attempts for a particular username 
from the same IP address. This component requires and depends on 
the [CAS auditing functionality](../audits/Audits-MongoDb.html) via MongoDb.
Failed attempts are found by the audit action that records an authentication failure and by the application code of the
audit records, both of which can be defined through CAS properties.

Enable the following module in your configuration overlay:

{% include_cached casmodule.html group="org.apereo.cas" module="cas-server-support-throttle-mongo" %}

{% include_cached casproperties.html properties="cas.audit.mongo" %}
